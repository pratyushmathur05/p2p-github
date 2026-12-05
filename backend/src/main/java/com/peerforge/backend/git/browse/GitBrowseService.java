package com.peerforge.backend.git.browse;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.peerforge.backend.common.InvalidRequestException;
import com.peerforge.backend.common.ResourceNotFoundException;
import com.peerforge.backend.git.GitRefInfo;
import com.peerforge.backend.git.GitStorageService;
import com.peerforge.backend.repositories.RepositoryPeerEntity;
import com.peerforge.backend.repositories.RepositoryPeerStore;
import com.peerforge.backend.repositories.identity.RepositoryIdService;
import com.peerforge.backend.repositories.sigref.SignedRefInventory;
import org.eclipse.jgit.diff.RawText;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevTree;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

@Service
public class GitBrowseService {

    private static final String NAMESPACES_PREFIX = "refs/namespaces/";
    private static final Pattern OID_PATTERN = Pattern.compile("^[0-9a-f]{40}$");
    private static final int MAX_COMMIT_LIMIT = 100;
    private static final int MAX_BLOB_BYTES = 1024 * 1024; // 1 MiB

    private final RepositoryIdService repositoryIdService;
    private final GitStorageService gitStorageService;
    private final RepositoryPeerStore peerStore;
    private final ObjectMapper objectMapper;

    public GitBrowseService(
            RepositoryIdService repositoryIdService,
            GitStorageService gitStorageService,
            RepositoryPeerStore peerStore,
            ObjectMapper objectMapper
    ) {
        this.repositoryIdService = repositoryIdService;
        this.gitStorageService = gitStorageService;
        this.peerStore = peerStore;
        this.objectMapper = objectMapper;
    }

    public List<CommitInfo> listCommits(String rid, String ref, String peerId, int limit, int offset) {
        if (limit < 1 || limit > MAX_COMMIT_LIMIT) {
            throw new InvalidRequestException("limit must be between 1 and " + MAX_COMMIT_LIMIT);
        }
        if (offset < 0) {
            throw new InvalidRequestException("offset must be >= 0");
        }
        Path repoPath = requireRepoPath(rid);
        validateOptionalPeerId(peerId);

        try (Repository repo = openBareRepository(repoPath);
             RevWalk rw = new RevWalk(repo)) {
            Optional<ObjectId> headId = resolveCommitId(repo, ref, peerId);
            if (headId.isEmpty()) {
                return List.of();
            }

            RevCommit start = rw.parseCommit(headId.get());
            rw.markStart(start);

            List<CommitInfo> commits = new ArrayList<>();
            int idx = 0;
            for (RevCommit c : rw) {
                if (idx++ < offset) {
                    continue;
                }
                if (commits.size() >= limit) {
                    break;
                }
                commits.add(toCommitInfo(c));
            }
            return commits;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to list commits for RID: " + rid, e);
        }
    }

    public List<TreeEntryInfo> listTree(String rid, String ref, String peerId, String rawPath) {
        String normalizedPath = normalizeRepoPath(rawPath, false);
        Path repoPath = requireRepoPath(rid);
        validateOptionalPeerId(peerId);

        try (Repository repo = openBareRepository(repoPath);
             RevWalk rw = new RevWalk(repo);
             ObjectReader reader = repo.newObjectReader()) {
            Optional<ObjectId> commitId = resolveCommitId(repo, ref, peerId);
            if (commitId.isEmpty()) {
                if (!normalizedPath.isEmpty()) {
                    throw new ResourceNotFoundException("Path not found in empty repository: " + normalizedPath);
                }
                return List.of();
            }

            RevTree rootTree = rw.parseCommit(commitId.get()).getTree();
            ObjectId targetTreeId = rootTree.getId();

            if (!normalizedPath.isEmpty()) {
                try (TreeWalk subWalk = TreeWalk.forPath(repo, normalizedPath, rootTree)) {
                    if (subWalk == null || !subWalk.isSubtree()) {
                        throw new ResourceNotFoundException("Directory not found: " + normalizedPath);
                    }
                    targetTreeId = subWalk.getObjectId(0);
                }
            }

            List<TreeEntryInfo> entries = new ArrayList<>();
            try (TreeWalk tw = new TreeWalk(reader)) {
                tw.addTree(targetTreeId);
                tw.setRecursive(false);
                while (tw.next()) {
                    String name = tw.getNameString();
                    String fullPath = normalizedPath.isEmpty() ? name : normalizedPath + "/" + name;
                    ObjectId oid = tw.getObjectId(0);
                    boolean isTree = FileMode.TREE.equals(tw.getFileMode(0));
                    long size = isTree ? 0L : reader.getObjectSize(oid, Constants.OBJ_BLOB);
                    entries.add(new TreeEntryInfo(
                            name,
                            fullPath,
                            isTree ? "TREE" : "BLOB",
                            oid.getName(),
                            size
                    ));
                }
            }

            entries.sort(Comparator
                    .comparing((TreeEntryInfo e) -> !"TREE".equals(e.type()))
                    .thenComparing(TreeEntryInfo::name));
            return entries;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to list tree for RID: " + rid, e);
        }
    }

    public BlobContentInfo getBlob(String rid, String ref, String peerId, String rawPath) {
        String normalizedPath = normalizeRepoPath(rawPath, true);
        Path repoPath = requireRepoPath(rid);
        validateOptionalPeerId(peerId);

        try (Repository repo = openBareRepository(repoPath);
             RevWalk rw = new RevWalk(repo)) {
            Optional<ObjectId> commitId = resolveCommitId(repo, ref, peerId);
            if (commitId.isEmpty()) {
                throw new ResourceNotFoundException("File not found: " + normalizedPath);
            }

            RevTree rootTree = rw.parseCommit(commitId.get()).getTree();
            ObjectId blobId;
            try (TreeWalk tw = TreeWalk.forPath(repo, normalizedPath, rootTree)) {
                if (tw == null || tw.isSubtree()) {
                    throw new ResourceNotFoundException("File not found: " + normalizedPath);
                }
                blobId = tw.getObjectId(0);
            }

            ObjectLoader loader = repo.open(blobId, Constants.OBJ_BLOB);
            long totalSize = loader.getSize();

            boolean binary;
            try (InputStream probe = loader.openStream()) {
                binary = RawText.isBinary(probe);
            }
            if (binary) {
                return new BlobContentInfo(normalizedPath, blobId.getName(), totalSize, true, false, null);
            }

            boolean truncated = totalSize > MAX_BLOB_BYTES;
            int toRead = (int) Math.min(totalSize, MAX_BLOB_BYTES);
            byte[] buf;
            try (InputStream in = loader.openStream()) {
                buf = in.readNBytes(toRead);
            }
            String content = new String(buf, StandardCharsets.UTF_8);
            return new BlobContentInfo(normalizedPath, blobId.getName(), totalSize, false, truncated, content);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read blob for RID: " + rid, e);
        }
    }

    public List<RepositoryPeerInfo> listPeers(String rid) {
        requireRepoPath(rid);

        Set<String> diskPeers = new LinkedHashSet<>();
        for (GitRefInfo ref : gitStorageService.listRefs(rid, null)) {
            if (ref.peerId() != null && !ref.peerId().isBlank()) {
                diskPeers.add(ref.peerId());
            }
        }

        Map<String, RepositoryPeerInfo> merged = new LinkedHashMap<>();
        for (RepositoryPeerEntity entity : peerStore.findByRid(rid)) {
            Long sigrefTs = extractSigrefTimestamp(entity.getSigrefJson());
            merged.put(entity.getPeerId(), new RepositoryPeerInfo(
                    entity.getPeerId(),
                    entity.getRefsDigest(),
                    sigrefTs,
                    entity.getLastSyncedAt(),
                    diskPeers.contains(entity.getPeerId())
            ));
        }

        for (String diskPeer : diskPeers) {
            merged.computeIfAbsent(diskPeer, pid -> new RepositoryPeerInfo(
                    pid, null, null, null, true
            ));
        }

        return new ArrayList<>(merged.values());
    }

    private Long extractSigrefTimestamp(String sigrefJson) {
        if (sigrefJson == null || sigrefJson.isBlank()) {
            return null;
        }
        try {
            SignedRefInventory inv = objectMapper.readValue(sigrefJson, SignedRefInventory.class);
            return inv.timestamp();
        } catch (IOException e) {
            return null;
        }
    }

    private Optional<ObjectId> resolveCommitId(Repository repo, String ref, String peerId) throws IOException {
        boolean hasExplicitRef = ref != null && !ref.isBlank();
        String trimmedRef = hasExplicitRef ? ref.trim() : null;

        if (hasExplicitRef && OID_PATTERN.matcher(trimmedRef).matches()) {
            ObjectId oid = ObjectId.fromString(trimmedRef);
            if (repo.getObjectDatabase().has(oid)) {
                return Optional.of(oid);
            }
            throw new ResourceNotFoundException("Commit not found: " + trimmedRef);
        }

        if (peerId != null && !peerId.isBlank()) {
            String nsPrefix = NAMESPACES_PREFIX + peerId.trim() + "/";
            if (!hasExplicitRef || "HEAD".equals(trimmedRef)) {
                Ref resolved = firstExistingRef(repo,
                        nsPrefix + "refs/heads/main",
                        nsPrefix + "refs/heads/master");
                if (resolved != null && resolved.getObjectId() != null) {
                    return Optional.of(resolved.getObjectId());
                }
                List<Ref> nsHeads = repo.getRefDatabase().getRefsByPrefix(nsPrefix + "refs/heads/");
                for (Ref r : nsHeads) {
                    if (r.getObjectId() != null) {
                        return Optional.of(r.getObjectId());
                    }
                }
                if (hasExplicitRef) {
                    throw new ResourceNotFoundException("Ref not found in peer namespace: " + trimmedRef);
                }
                return Optional.empty();
            }

            Ref resolved = firstExistingRef(repo,
                    nsPrefix + trimmedRef,
                    nsPrefix + "refs/heads/" + trimmedRef,
                    nsPrefix + "refs/tags/" + trimmedRef);
            if (resolved != null && resolved.getObjectId() != null) {
                return Optional.of(resolved.getObjectId());
            }
            throw new ResourceNotFoundException("Ref not found in peer namespace: " + trimmedRef);
        }

        // No peerId: check standard refs first, then fall back to peer namespaces.
        if (!hasExplicitRef) {
            Ref resolved = firstExistingRef(repo, "HEAD", "refs/heads/main", "refs/heads/master");
            if (resolved != null && resolved.getObjectId() != null) {
                return Optional.of(resolved.getObjectId());
            }
            for (Ref r : repo.getRefDatabase().getRefsByPrefix("refs/heads/")) {
                if (r.getObjectId() != null) {
                    return Optional.of(r.getObjectId());
                }
            }
            for (Ref r : repo.getRefDatabase().getRefsByPrefix(NAMESPACES_PREFIX)) {
                if (r.getObjectId() != null && r.getName().contains("/refs/heads/")) {
                    return Optional.of(r.getObjectId());
                }
            }
            return Optional.empty();
        }

        Ref resolved = firstExistingRef(repo,
                trimmedRef,
                "refs/heads/" + trimmedRef,
                "refs/tags/" + trimmedRef);
        if (resolved != null && resolved.getObjectId() != null) {
            return Optional.of(resolved.getObjectId());
        }
        for (Ref r : repo.getRefDatabase().getRefsByPrefix(NAMESPACES_PREFIX)) {
            if (r.getObjectId() != null && (r.getName().endsWith("/" + trimmedRef)
                    || r.getName().endsWith("/refs/heads/" + trimmedRef)
                    || r.getName().endsWith("/refs/tags/" + trimmedRef))) {
                return Optional.of(r.getObjectId());
            }
        }
        throw new ResourceNotFoundException("Ref not found: " + trimmedRef);
    }

    private static Ref firstExistingRef(Repository repo, String... candidates) throws IOException {
        for (String name : candidates) {
            Ref r = repo.exactRef(name);
            if (r != null && r.getObjectId() != null) {
                return r;
            }
        }
        return null;
    }

    private Path requireRepoPath(String rid) {
        repositoryIdService.validateRid(rid);
        if (!gitStorageService.repositoryExists(rid)) {
            throw new ResourceNotFoundException("Repository not found: " + rid);
        }
        return gitStorageService.resolveSafeRepoPath(rid);
    }

    private void validateOptionalPeerId(String peerId) {
        if (peerId != null && !peerId.isBlank()) {
            repositoryIdService.validatePeerId(peerId.trim());
        }
    }

    static String normalizeRepoPath(String rawPath, boolean requireNonEmpty) {
        if (rawPath == null || rawPath.isBlank()) {
            if (requireNonEmpty) {
                throw new InvalidRequestException("File path must not be blank");
            }
            return "";
        }
        String trimmed = rawPath.trim();
        if (trimmed.contains("\\") || trimmed.indexOf('\0') >= 0 || trimmed.startsWith("/")) {
            throw new InvalidRequestException("Invalid repository path: " + rawPath);
        }
        while (trimmed.endsWith("/") && trimmed.length() > 1) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if ("/".equals(trimmed)) {
            if (requireNonEmpty) {
                throw new InvalidRequestException("File path must not be root '/'");
            }
            return "";
        }
        for (String seg : trimmed.split("/", -1)) {
            if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)) {
                throw new InvalidRequestException("Invalid path segment in repository path: " + rawPath);
            }
        }
        return trimmed;
    }

    private static CommitInfo toCommitInfo(RevCommit c) {
        PersonIdent author = c.getAuthorIdent();
        Instant when = Instant.ofEpochSecond(c.getCommitTime());
        List<String> parents = new ArrayList<>(c.getParentCount());
        for (RevCommit p : c.getParents()) {
            parents.add(p.getId().getName());
        }
        String oid = c.getId().getName();
        return new CommitInfo(
                oid,
                oid.substring(0, 7),
                c.getShortMessage(),
                c.getFullMessage(),
                author != null ? author.getName() : "",
                author != null ? author.getEmailAddress() : "",
                OffsetDateTime.ofInstant(when, ZoneOffset.UTC),
                parents
        );
    }

    private static Repository openBareRepository(Path repoPath) throws IOException {
        return new FileRepositoryBuilder()
                .setGitDir(repoPath.toFile())
                .setBare()
                .setMustExist(true)
                .build();
    }
}
