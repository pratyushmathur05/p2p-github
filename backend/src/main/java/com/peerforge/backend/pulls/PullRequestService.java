package com.peerforge.backend.pulls;

import com.peerforge.backend.common.InvalidRequestException;
import com.peerforge.backend.common.ResourceConflictException;
import com.peerforge.backend.common.ResourceNotFoundException;
import com.peerforge.backend.git.GitStorageService;
import com.peerforge.backend.git.browse.CommitInfo;
import com.peerforge.backend.git.http.GitHttpProperties;
import com.peerforge.backend.p2p.P2PClient;
import com.peerforge.backend.p2p.P2PProperties;
import com.peerforge.backend.repositories.ReplicationService;
import com.peerforge.backend.repositories.RepositoryEntity;
import com.peerforge.backend.repositories.RepositoryMetadataStore;
import com.peerforge.backend.repositories.RepositoryService;
import com.peerforge.backend.repositories.identity.RepositoryIdService;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.merge.MergeStrategy;
import org.eclipse.jgit.merge.Merger;
import org.eclipse.jgit.merge.ResolveMerger;
import org.eclipse.jgit.patch.FileHeader;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.revwalk.filter.RevFilter;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.treewalk.AbstractTreeIterator;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;
import org.eclipse.jgit.treewalk.EmptyTreeIterator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class PullRequestService {

    private static final Logger log = LoggerFactory.getLogger(PullRequestService.class);

    public static final String STATUS_OPEN = "OPEN";
    public static final String STATUS_MERGED = "MERGED";
    public static final String STATUS_CLOSED = "CLOSED";

    private static final String NAMESPACES_PREFIX = "refs/namespaces/";
    private static final int MAX_TOTAL_PATCH_BYTES = 512 * 1024; // 512 KiB

    private final RepositoryIdService repositoryIdService;
    private final GitStorageService gitStorageService;
    private final RepositoryMetadataStore metadataStore;
    private final RepositoryService repositoryService;
    private final ReplicationService replicationService;
    private final PullRequestStore pullRequestStore;
    private final PullRequestCommentStore commentStore;
    private final P2PClient p2pClient;
    private final P2PProperties p2pProperties;
    private final GitHttpProperties gitHttpProperties;

    public PullRequestService(
            RepositoryIdService repositoryIdService,
            GitStorageService gitStorageService,
            RepositoryMetadataStore metadataStore,
            RepositoryService repositoryService,
            ReplicationService replicationService,
            PullRequestStore pullRequestStore,
            PullRequestCommentStore commentStore,
            P2PClient p2pClient,
            P2PProperties p2pProperties,
            GitHttpProperties gitHttpProperties
    ) {
        this.repositoryIdService = repositoryIdService;
        this.gitStorageService = gitStorageService;
        this.metadataStore = metadataStore;
        this.repositoryService = repositoryService;
        this.replicationService = replicationService;
        this.pullRequestStore = pullRequestStore;
        this.commentStore = commentStore;
        this.p2pClient = p2pClient;
        this.p2pProperties = p2pProperties;
        this.gitHttpProperties = gitHttpProperties;
    }

    @Transactional
    public PullRequestDtos.PullRequestResponse createPullRequest(
            String rid,
            PullRequestDtos.CreatePullRequestRequest request,
            Authentication authentication
    ) {
        repositoryIdService.validateRid(rid);
        RepositoryEntity repoEntity = metadataStore.findByRidForUpdate(rid)
                .orElseThrow(() -> new ResourceNotFoundException("Repository not found: " + rid));
        if (!gitStorageService.repositoryExists(rid)) {
            throw new ResourceNotFoundException("Bare repository not found for RID: " + rid);
        }
        Path repoPath = gitStorageService.resolveSafeRepoPath(rid);
        String sourcePeerId = normalizeOptionalPeerId(request.sourcePeerId());
        String sourceRef = normalizeBranchRef(request.sourceRef());
        String targetRef = normalizeBranchRef(request.targetRef());

        try (Repository repo = openBareRepository(repoPath);
             RevWalk rw = new RevWalk(repo)) {
            ResolvedRef target = resolveTargetRef(repo, targetRef)
                    .orElseThrow(() -> new ResourceNotFoundException("Target ref not found: " + targetRef));
            ResolvedRef source = resolveSourceRef(repo, sourceRef, sourcePeerId)
                    .orElseThrow(() -> new ResourceNotFoundException("Source ref not found: " + sourceRef));

            RevCommit targetCommit = rw.parseCommit(target.objectId());
            RevCommit sourceCommit = rw.parseCommit(source.objectId());
            if (targetCommit.getId().equals(sourceCommit.getId())) {
                throw new InvalidRequestException("Source and target refs point to the same commit");
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to resolve refs for pull request", e);
        }

        int nextNumber = repoEntity.allocateNextPrNumber();
        metadataStore.save(repoEntity);
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        PullRequestEntity entity = new PullRequestEntity(
                UUID.randomUUID(),
                rid,
                nextNumber,
                request.title().trim(),
                request.description() != null ? request.description().trim() : null,
                authentication.getName(),
                sourceRef,
                sourcePeerId,
                targetRef,
                STATUS_OPEN,
                now,
                now
        );
        return PullRequestDtos.PullRequestResponse.fromEntity(pullRequestStore.save(entity));
    }

    @Transactional(readOnly = true)
    public List<PullRequestDtos.PullRequestResponse> listPullRequests(String rid, String status) {
        requireRepoExists(rid);
        List<PullRequestEntity> entities;
        if (status != null && !status.isBlank()) {
            String normalized = status.trim().toUpperCase();
            if (!STATUS_OPEN.equals(normalized) && !STATUS_MERGED.equals(normalized) && !STATUS_CLOSED.equals(normalized)) {
                throw new InvalidRequestException("Invalid PR status filter: " + status);
            }
            entities = pullRequestStore.findByRidAndStatusOrderByPrNumberDesc(rid, normalized);
        } else {
            entities = pullRequestStore.findByRidOrderByPrNumberDesc(rid);
        }
        return entities.stream().map(PullRequestDtos.PullRequestResponse::fromEntity).toList();
    }

    @Transactional(readOnly = true)
    public PullRequestDtos.PullRequestResponse getPullRequest(String rid, int prNumber) {
        return PullRequestDtos.PullRequestResponse.fromEntity(requirePullRequest(rid, prNumber));
    }

    @Transactional(readOnly = true)
    public PullRequestDtos.PullRequestDiffResponse getPullRequestDiff(String rid, int prNumber) {
        PullRequestEntity pr = requirePullRequest(rid, prNumber);
        Path repoPath = requireRepoPath(rid);

        try (Repository repo = openBareRepository(repoPath);
             RevWalk rw = new RevWalk(repo)) {
            ResolvedRef target = resolveTargetRef(repo, pr.getTargetRef())
                    .orElseThrow(() -> new ResourceNotFoundException("Target ref not found: " + pr.getTargetRef()));
            ResolvedRef source = resolveSourceRef(repo, pr.getSourceRef(), pr.getSourcePeerId())
                    .orElseThrow(() -> new ResourceNotFoundException("Source ref not found: " + pr.getSourceRef()));

            RevCommit targetCommit = rw.parseCommit(target.objectId());
            RevCommit sourceCommit = rw.parseCommit(source.objectId());

            RevCommit baseCommit = findMergeBase(repo, targetCommit.getId(), sourceCommit.getId());
            List<CommitInfo> commitsAhead = listCommitsAhead(repo, targetCommit.getId(), sourceCommit.getId());
            List<PullRequestDtos.DiffFileEntry> files = computeDiffFiles(repo, baseCommit, sourceCommit);

            return new PullRequestDtos.PullRequestDiffResponse(
                    pr.getPrNumber(),
                    baseCommit != null ? baseCommit.getId().getName() : null,
                    sourceCommit.getId().getName(),
                    targetCommit.getId().getName(),
                    commitsAhead,
                    files
            );
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to compute pull request diff", e);
        }
    }

    @Transactional
    public PullRequestDtos.PullRequestResponse mergePullRequest(
            String rid,
            int prNumber,
            Authentication authentication
    ) {
        return mergePullRequest(rid, prNumber, PullRequestDtos.MergeStrategyType.MERGE_COMMIT, authentication);
    }

    @Transactional
    public PullRequestDtos.PullRequestResponse mergePullRequest(
            String rid,
            int prNumber,
            PullRequestDtos.MergeStrategyType strategy,
            Authentication authentication
    ) {
        repositoryService.assertCanPushOrSync(rid, authentication);
        PullRequestEntity pr = requirePullRequest(rid, prNumber);
        if (!STATUS_OPEN.equals(pr.getStatus())) {
            throw new ResourceConflictException("Pull request #" + prNumber + " is already " + pr.getStatus());
        }

        PullRequestDtos.MergeStrategyType effectiveStrategy =
                strategy != null ? strategy : PullRequestDtos.MergeStrategyType.MERGE_COMMIT;
        Path repoPath = requireRepoPath(rid);
        String username = authentication.getName();
        String localPeerId = resolveLocalPeerId();

        String mergedOidHex;
        String updatedTargetRefName;
        try (Repository repo = openBareRepository(repoPath);
             RevWalk rw = new RevWalk(repo)) {
            ResolvedRef target = resolveTargetRef(repo, pr.getTargetRef())
                    .orElseThrow(() -> new ResourceNotFoundException("Target ref not found: " + pr.getTargetRef()));
            ResolvedRef source = resolveSourceRef(repo, pr.getSourceRef(), pr.getSourcePeerId())
                    .orElseThrow(() -> new ResourceNotFoundException("Source ref not found: " + pr.getSourceRef()));

            RevCommit targetCommit = rw.parseCommit(target.objectId());
            RevCommit sourceCommit = rw.parseCommit(source.objectId());

            ObjectId newTargetCommitId;
            if (effectiveStrategy == PullRequestDtos.MergeStrategyType.FAST_FORWARD) {
                if (!rw.isMergedInto(targetCommit, sourceCommit)) {
                    throw new ResourceConflictException(
                            "Target branch has diverged; fast-forward merge is not possible");
                }
                newTargetCommitId = sourceCommit.getId();
            } else {
                Merger merger = MergeStrategy.RECURSIVE.newMerger(repo, true);
                boolean merged = merger.merge(targetCommit, sourceCommit);
                if (!merged) {
                    List<String> conflicts = (merger instanceof ResolveMerger rm) ? rm.getUnmergedPaths() : List.of();
                    String detail = conflicts.isEmpty()
                            ? "Merge conflict detected"
                            : "Merge conflict in files: " + String.join(", ", conflicts);
                    throw new ResourceConflictException(detail);
                }

                try (ObjectInserter inserter = repo.newObjectInserter()) {
                    PersonIdent ident = new PersonIdent(username, username + "@peerforge.local");
                    CommitBuilder cb = new CommitBuilder();
                    cb.setTreeId(merger.getResultTreeId());
                    if (effectiveStrategy == PullRequestDtos.MergeStrategyType.SQUASH) {
                        cb.setParentIds(targetCommit.getId());
                        cb.setMessage("Squash merge pull request #" + pr.getPrNumber() + ": " + pr.getTitle() + "\n");
                    } else {
                        cb.setParentIds(targetCommit.getId(), sourceCommit.getId());
                        cb.setMessage("Merge pull request #" + pr.getPrNumber() + ": " + pr.getTitle() + "\n");
                    }
                    cb.setAuthor(ident);
                    cb.setCommitter(ident);
                    newTargetCommitId = inserter.insert(cb);
                    inserter.flush();
                }
            }

            updatedTargetRefName = target.fullRefName();
            RefUpdate update = repo.updateRef(updatedTargetRefName);
            update.setExpectedOldObjectId(targetCommit.getId());
            update.setNewObjectId(newTargetCommitId);
            update.setRefLogMessage("merge pr #" + pr.getPrNumber() + " (" + effectiveStrategy + ")", false);
            RefUpdate.Result result = update.update();
            if (result != RefUpdate.Result.FAST_FORWARD
                    && result != RefUpdate.Result.NEW
                    && result != RefUpdate.Result.FORCED) {
                throw new ResourceConflictException("Target ref update conflict (" + result + "); please retry");
            }
            mergedOidHex = newTargetCommitId.getName();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to execute bare-repo merge", e);
        }

        if (localPeerId != null && !localPeerId.isBlank() && !updatedTargetRefName.startsWith(NAMESPACES_PREFIX)) {
            try {
                gitStorageService.updateNamespacedRef(rid, localPeerId, updatedTargetRefName, mergedOidHex);
            } catch (Exception e) {
                log.warn("Failed to mirror merged ref {} to namespace {} for RID {}: {}",
                        updatedTargetRefName, localPeerId, rid, e.getMessage());
            }
        }

        if (p2pProperties.isEnabled()) {
            try {
                replicationService.announceRepository(rid);
            } catch (Exception e) {
                log.warn("Post-merge P2P announcement failed for RID {}: {}", rid, e.getMessage());
            }
        }

        pr.markMerged(username, mergedOidHex, OffsetDateTime.now(ZoneOffset.UTC));
        return PullRequestDtos.PullRequestResponse.fromEntity(pullRequestStore.save(pr));
    }

    @Transactional
    public PullRequestDtos.PullRequestResponse closePullRequest(
            String rid,
            int prNumber,
            Authentication authentication
    ) {
        RepositoryEntity repo = requireRepoExists(rid);
        PullRequestEntity pr = requirePullRequest(rid, prNumber);

        String username = authentication.getName();
        boolean isAuthor = pr.getAuthorUsername().equals(username);
        boolean isOwner = repo.getOwnerUsername() != null && repo.getOwnerUsername().equals(username);
        boolean isAdmin = authentication.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
        if (!isAuthor && !isOwner && !isAdmin) {
            throw new AccessDeniedException("Only PR author, repository owner, or ADMIN may close this pull request");
        }

        if (!STATUS_OPEN.equals(pr.getStatus())) {
            throw new ResourceConflictException("Pull request #" + prNumber + " is already " + pr.getStatus());
        }

        pr.markClosed(OffsetDateTime.now(ZoneOffset.UTC));
        return PullRequestDtos.PullRequestResponse.fromEntity(pullRequestStore.save(pr));
    }

    @Transactional(readOnly = true)
    public List<PullRequestDtos.PullRequestCommentResponse> listComments(String rid, int prNumber) {
        PullRequestEntity pr = requirePullRequest(rid, prNumber);
        return commentStore.findByPullRequestIdOrderByCreatedAtAsc(pr.getId())
                .stream()
                .map(PullRequestDtos.PullRequestCommentResponse::fromEntity)
                .toList();
    }

    @Transactional
    public PullRequestDtos.PullRequestCommentResponse addComment(
            String rid,
            int prNumber,
            PullRequestDtos.CreateCommentRequest request,
            Authentication authentication
    ) {
        PullRequestEntity pr = requirePullRequest(rid, prNumber);
        PullRequestCommentEntity saved = commentStore.save(new PullRequestCommentEntity(
                UUID.randomUUID(),
                pr.getId(),
                authentication.getName(),
                request.body().trim(),
                OffsetDateTime.now(ZoneOffset.UTC)
        ));
        return PullRequestDtos.PullRequestCommentResponse.fromEntity(saved);
    }

    private RepositoryEntity requireRepoExists(String rid) {
        repositoryIdService.validateRid(rid);
        return metadataStore.findById(rid)
                .orElseThrow(() -> new ResourceNotFoundException("Repository not found: " + rid));
    }

    private Path requireRepoPath(String rid) {
        requireRepoExists(rid);
        if (!gitStorageService.repositoryExists(rid)) {
            throw new ResourceNotFoundException("Bare repository not found for RID: " + rid);
        }
        return gitStorageService.resolveSafeRepoPath(rid);
    }

    private PullRequestEntity requirePullRequest(String rid, int prNumber) {
        requireRepoExists(rid);
        return pullRequestStore.findByRidAndPrNumber(rid, prNumber)
                .orElseThrow(() -> new ResourceNotFoundException("Pull request #" + prNumber + " not found for RID: " + rid));
    }

    private Optional<ResolvedRef> resolveTargetRef(Repository repo, String targetRef) throws IOException {
        Ref direct = repo.exactRef(targetRef);
        if (direct != null && direct.getObjectId() != null) {
            return Optional.of(new ResolvedRef(targetRef, direct.getObjectId()));
        }
        String localPeerId = resolveLocalPeerId();
        if (localPeerId != null) {
            String nsRef = NAMESPACES_PREFIX + localPeerId + "/" + targetRef;
            Ref namespaced = repo.exactRef(nsRef);
            if (namespaced != null && namespaced.getObjectId() != null) {
                return Optional.of(new ResolvedRef(nsRef, namespaced.getObjectId()));
            }
        }
        return Optional.empty();
    }

    private Optional<ResolvedRef> resolveSourceRef(Repository repo, String sourceRef, String sourcePeerId)
            throws IOException {
        if (sourcePeerId != null) {
            String nsRef = NAMESPACES_PREFIX + sourcePeerId + "/" + sourceRef;
            Ref namespaced = repo.exactRef(nsRef);
            if (namespaced != null && namespaced.getObjectId() != null) {
                return Optional.of(new ResolvedRef(nsRef, namespaced.getObjectId()));
            }
            return Optional.empty();
        }
        return resolveTargetRef(repo, sourceRef);
    }

    private String normalizeOptionalPeerId(String peerId) {
        if (peerId == null || peerId.isBlank()) {
            return null;
        }
        String trimmed = peerId.trim();
        repositoryIdService.validatePeerId(trimmed);
        return trimmed;
    }

    private static String normalizeBranchRef(String rawRef) {
        String trimmed = rawRef != null ? rawRef.trim() : "";
        if (trimmed.isEmpty()) {
            throw new InvalidRequestException("Ref must not be blank");
        }
        String normalized = trimmed.startsWith("refs/") ? trimmed : "refs/heads/" + trimmed;
        if (!Repository.isValidRefName(normalized)) {
            throw new InvalidRequestException("Invalid Git ref name: " + rawRef);
        }
        return normalized;
    }

    private String resolveLocalPeerId() {
        if (p2pProperties.isEnabled()) {
            try {
                String peerId = p2pClient.getNodeInfo().peerId();
                if (peerId != null && !peerId.isBlank()) {
                    return peerId;
                }
            } catch (Exception e) {
                log.warn("Unable to query local Peer ID from P2P node: {}", e.getMessage());
            }
        }
        String fallback = gitHttpProperties.getDefaultLocalPeerId();
        if (fallback != null && !fallback.isBlank()) {
            repositoryIdService.validatePeerId(fallback.trim());
            return fallback.trim();
        }
        return null;
    }

    private static RevCommit findMergeBase(Repository repo, ObjectId targetId, ObjectId sourceId) throws IOException {
        try (RevWalk rw = new RevWalk(repo)) {
            rw.setRevFilter(RevFilter.MERGE_BASE);
            rw.markStart(rw.parseCommit(targetId));
            rw.markStart(rw.parseCommit(sourceId));
            return rw.next();
        }
    }

    private static List<CommitInfo> listCommitsAhead(Repository repo, ObjectId targetId, ObjectId sourceId)
            throws IOException {
        try (RevWalk rw = new RevWalk(repo)) {
            rw.markStart(rw.parseCommit(sourceId));
            rw.markUninteresting(rw.parseCommit(targetId));
            List<CommitInfo> commits = new ArrayList<>();
            for (RevCommit c : rw) {
                PersonIdent author = c.getAuthorIdent();
                OffsetDateTime commitTime = OffsetDateTime.ofInstant(
                        Instant.ofEpochSecond(c.getCommitTime()), ZoneOffset.UTC);
                List<String> parents = Arrays.stream(c.getParents())
                        .map(p -> p.getId().getName())
                        .toList();
                commits.add(new CommitInfo(
                        c.getId().getName(),
                        c.getId().abbreviate(7).name(),
                        c.getShortMessage(),
                        c.getFullMessage(),
                        author != null ? author.getName() : "",
                        author != null ? author.getEmailAddress() : "",
                        commitTime,
                        parents
                ));
            }
            return commits;
        }
    }

    private static List<PullRequestDtos.DiffFileEntry> computeDiffFiles(
            Repository repo,
            RevCommit baseCommit,
            RevCommit sourceCommit
    ) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DiffFormatter df = new DiffFormatter(baos)) {
            df.setRepository(repo);
            df.setDetectRenames(true);

            AbstractTreeIterator baseTree = baseCommit != null
                    ? treeParser(repo, baseCommit)
                    : new EmptyTreeIterator();
            AbstractTreeIterator sourceTree = treeParser(repo, sourceCommit);

            List<DiffEntry> entries = df.scan(baseTree, sourceTree);
            List<PullRequestDtos.DiffFileEntry> files = new ArrayList<>(entries.size());
            int totalBytes = 0;

            for (DiffEntry entry : entries) {
                baos.reset();
                FileHeader header = df.toFileHeader(entry);
                boolean binary = header.getPatchType() == FileHeader.PatchType.BINARY;
                boolean truncated = false;
                String patchText = "";
                int additions = 0;
                int deletions = 0;

                if (!binary) {
                    df.format(entry);
                    byte[] rawPatch = baos.toByteArray();
                    int remaining = MAX_TOTAL_PATCH_BYTES - totalBytes;
                    if (remaining <= 0) {
                        truncated = true;
                    } else if (rawPatch.length > remaining) {
                        truncated = true;
                        patchText = new String(rawPatch, 0, remaining, StandardCharsets.UTF_8);
                        totalBytes += remaining;
                    } else {
                        patchText = new String(rawPatch, StandardCharsets.UTF_8);
                        totalBytes += rawPatch.length;
                    }

                    for (String line : patchText.split("\r?\n")) {
                        if (line.startsWith("+") && !line.startsWith("+++")) {
                            additions++;
                        } else if (line.startsWith("-") && !line.startsWith("---")) {
                            deletions++;
                        }
                    }
                }

                files.add(new PullRequestDtos.DiffFileEntry(
                        entry.getOldPath(),
                        entry.getNewPath(),
                        entry.getChangeType().name(),
                        additions,
                        deletions,
                        binary,
                        truncated,
                        patchText
                ));
            }
            return files;
        }
    }

    private static CanonicalTreeParser treeParser(Repository repo, RevCommit commit) throws IOException {
        CanonicalTreeParser parser = new CanonicalTreeParser();
        try (var reader = repo.newObjectReader()) {
            parser.reset(reader, commit.getTree().getId());
        }
        return parser;
    }

    private static Repository openBareRepository(Path repoPath) throws IOException {
        return new FileRepositoryBuilder()
                .setGitDir(repoPath.toFile())
                .setBare()
                .setMustExist(true)
                .build();
    }

    private record ResolvedRef(String fullRefName, ObjectId objectId) {
    }
}
