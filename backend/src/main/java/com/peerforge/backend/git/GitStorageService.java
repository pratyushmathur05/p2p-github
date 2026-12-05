package com.peerforge.backend.git;

import com.peerforge.backend.common.InvalidRequestException;
import com.peerforge.backend.common.ResourceConflictException;
import com.peerforge.backend.common.ResourceNotFoundException;
import com.peerforge.backend.repositories.identity.RepositoryIdService;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.RepositoryCache;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.util.FS;
import org.eclipse.jgit.util.FileUtils;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

@Service
public class GitStorageService {

    private static final String NAMESPACES_PREFIX = "refs/namespaces/";
    private static final String SIGREFS_PREFIX = "refs/peerforge/sigrefs/";
    private static final Pattern OBJECT_ID_PATTERN = Pattern.compile("^[0-9a-f]{40}$");

    private final Path repositoriesRoot;
    private final RepositoryIdService repositoryIdService;

    public GitStorageService(StorageProperties properties, RepositoryIdService repositoryIdService) {
        this.repositoriesRoot = properties.getRepositoriesDir().toAbsolutePath().normalize();
        this.repositoryIdService = repositoryIdService;
    }

    public Path resolveSafeRepoPath(String rid) {
        repositoryIdService.validateRid(rid);
        Path resolved = repositoriesRoot.resolve(rid + ".git").normalize();
        if (!resolved.startsWith(repositoriesRoot) || !repositoriesRoot.equals(resolved.getParent())) {
            throw new InvalidRequestException("Unsafe repository storage path");
        }
        return resolved;
    }

    public Path initBareRepository(String rid) {
        Path repoPath = resolveSafeRepoPath(rid);
        if (Files.exists(repoPath)) {
            throw new ResourceConflictException("Bare Git repository already exists for RID: " + rid);
        }
        try {
            Files.createDirectories(repositoriesRoot);
            try (Git git = Git.init()
                    .setDirectory(repoPath.toFile())
                    .setBare(true)
                    .call()) {
                // Initialized and closed cleanly via try-with-resources.
                git.getRepository().getObjectDatabase();
            }
            return repoPath;
        } catch (GitAPIException | IOException e) {
            deleteQuietly(repoPath);
            throw new IllegalStateException("Failed to initialize bare Git repository for RID: " + rid, e);
        }
    }

    public boolean repositoryExists(String rid) {
        Path repoPath = resolveSafeRepoPath(rid);
        if (!Files.isDirectory(repoPath)) {
            return false;
        }
        return RepositoryCache.FileKey.isGitRepository(repoPath.toFile(), FS.DETECTED);
    }

    public List<GitRefInfo> listRefs(String rid, String peerId) {
        Path repoPath = requireExistingRepoPath(rid);
        String prefix = NAMESPACES_PREFIX;
        if (peerId != null && !peerId.isBlank()) {
            repositoryIdService.validatePeerId(peerId);
            prefix = NAMESPACES_PREFIX + peerId + "/";
        }

        try (Repository repo = openBareRepository(repoPath)) {
            List<Ref> refs = repo.getRefDatabase().getRefsByPrefix(prefix);
            return refs.stream()
                    .filter(r -> r.getObjectId() != null)
                    .map(r -> toGitRefInfo(r))
                    .sorted(Comparator.comparing(GitRefInfo::peerId).thenComparing(GitRefInfo::refName))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to list refs for RID: " + rid, e);
        }
    }

    public void updateNamespacedRef(String rid, String peerId, String refName, String objectIdHex) {
        Path repoPath = requireExistingRepoPath(rid);
        repositoryIdService.validatePeerId(peerId);

        if (objectIdHex == null || !OBJECT_ID_PATTERN.matcher(objectIdHex).matches()) {
            throw new InvalidRequestException("Invalid Git object ID: expected 40 lowercase hex characters");
        }
        String normalizedRef = normalizeRelativeRefName(refName);
        String fullRefName = NAMESPACES_PREFIX + peerId + "/" + normalizedRef;
        if (!Repository.isValidRefName(fullRefName)) {
            throw new InvalidRequestException("Invalid Git ref name: " + refName);
        }

        ObjectId targetId = ObjectId.fromString(objectIdHex);
        try (Repository repo = openBareRepository(repoPath)) {
            if (!repo.getObjectDatabase().has(targetId)) {
                throw new InvalidRequestException("Target Git object does not exist in repository: " + objectIdHex);
            }
            RefUpdate update = repo.updateRef(fullRefName);
            update.setNewObjectId(targetId);
            update.setForceUpdate(true);
            RefUpdate.Result result = update.update();
            if (result != RefUpdate.Result.NEW
                    && result != RefUpdate.Result.FAST_FORWARD
                    && result != RefUpdate.Result.FORCED
                    && result != RefUpdate.Result.NO_CHANGE) {
                throw new IllegalStateException("Unexpected JGit ref update result: " + result);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to update ref " + fullRefName + " for RID: " + rid, e);
        }
    }

    public void deleteRepository(String rid) {
        Path repoPath = resolveSafeRepoPath(rid);
        if (!Files.exists(repoPath)) {
            return;
        }
        try {
            FileUtils.delete(repoPath.toFile(), FileUtils.RECURSIVE | FileUtils.RETRY);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to delete bare Git repository for RID: " + rid, e);
        }
    }

    public void storeSigRefBlob(String rid, String peerId, byte[] sigRefJsonBytes) {
        Path repoPath = requireExistingRepoPath(rid);
        repositoryIdService.validatePeerId(peerId);
        String fullRef = SIGREFS_PREFIX + peerId;

        try (Repository repo = openBareRepository(repoPath);
             ObjectInserter inserter = repo.newObjectInserter()) {
            ObjectId blobId = inserter.insert(Constants.OBJ_BLOB, sigRefJsonBytes);
            inserter.flush();

            RefUpdate update = repo.updateRef(fullRef);
            update.setNewObjectId(blobId);
            update.setForceUpdate(true);
            RefUpdate.Result result = update.update();
            if (result != RefUpdate.Result.NEW
                    && result != RefUpdate.Result.FORCED
                    && result != RefUpdate.Result.FAST_FORWARD
                    && result != RefUpdate.Result.NO_CHANGE) {
                throw new IllegalStateException("Unexpected sigref update result: " + result);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to store sigref blob for RID: " + rid, e);
        }
    }

    public Optional<byte[]> loadSigRefBlob(String rid, String peerId) {
        Path repoPath = requireExistingRepoPath(rid);
        repositoryIdService.validatePeerId(peerId);
        String fullRef = SIGREFS_PREFIX + peerId;

        try (Repository repo = openBareRepository(repoPath)) {
            Ref ref = repo.exactRef(fullRef);
            if (ref == null || ref.getObjectId() == null) {
                return Optional.empty();
            }
            ObjectLoader loader = repo.open(ref.getObjectId(), Constants.OBJ_BLOB);
            return Optional.of(loader.getBytes());
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to load sigref blob for RID: " + rid, e);
        }
    }

    private Path requireExistingRepoPath(String rid) {
        Path repoPath = resolveSafeRepoPath(rid);
        if (!Files.isDirectory(repoPath) || !RepositoryCache.FileKey.isGitRepository(repoPath.toFile(), FS.DETECTED)) {
            throw new ResourceNotFoundException("Repository not found: " + rid);
        }
        return repoPath;
    }

    private Repository openBareRepository(Path repoPath) throws IOException {
        return new FileRepositoryBuilder()
                .setGitDir(repoPath.toFile())
                .setBare()
                .setMustExist(true)
                .build();
    }

    private static String normalizeRelativeRefName(String refName) {
        if (refName == null || refName.isBlank()) {
            throw new InvalidRequestException("Ref name must not be blank");
        }
        String trimmed = refName.trim();
        if (trimmed.startsWith("/") || trimmed.endsWith("/") || trimmed.contains("..") || trimmed.startsWith(NAMESPACES_PREFIX)) {
            throw new InvalidRequestException("Invalid relative ref name: " + refName);
        }
        return trimmed.startsWith("refs/") ? trimmed : "refs/heads/" + trimmed;
    }

    private static GitRefInfo toGitRefInfo(Ref ref) {
        String full = ref.getName();
        String rest = full.substring(NAMESPACES_PREFIX.length());
        int slash = rest.indexOf('/');
        String peerId = slash > 0 ? rest.substring(0, slash) : "";
        String refName = slash > 0 ? rest.substring(slash + 1) : rest;
        return new GitRefInfo(peerId, refName, ref.getObjectId().getName());
    }

    private static void deleteQuietly(Path path) {
        if (Files.exists(path)) {
            try {
                FileUtils.delete(path.toFile(), FileUtils.RECURSIVE | FileUtils.RETRY);
            } catch (IOException ignored) {
                // Best-effort cleanup on failed init.
            }
        }
    }
}
