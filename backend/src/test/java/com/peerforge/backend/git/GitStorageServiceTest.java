package com.peerforge.backend.git;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.peerforge.backend.common.InvalidRequestException;
import com.peerforge.backend.common.ResourceConflictException;
import com.peerforge.backend.repositories.identity.RepositoryIdService;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GitStorageServiceTest {

    private static final String VALID_RID = "a".repeat(64);
    private static final String PEER_A = "12D3KooWG6eQWbVMG28MyvuZtCHDRGVPwrQytNQAJDTt1SigYKNd";
    private static final String PEER_B = "12D3KooWPr6UouCfWGw1Ag2mybAxZioW8a1sK2NENB9i4Qf1aCBq";

    @TempDir
    Path tempDir;

    private GitStorageService gitStorageService;

    @BeforeEach
    void setUp() {
        StorageProperties props = new StorageProperties();
        props.setRepositoriesDir(tempDir);
        gitStorageService = new GitStorageService(props, new RepositoryIdService(new ObjectMapper()));
    }

    @Test
    void initializesBareRepoRejectsDuplicatesAndDeletesCleanly() {
        assertThat(gitStorageService.repositoryExists(VALID_RID)).isFalse();

        Path repoPath = gitStorageService.initBareRepository(VALID_RID);
        assertThat(Files.isDirectory(repoPath)).isTrue();
        assertThat(gitStorageService.repositoryExists(VALID_RID)).isTrue();

        assertThatThrownBy(() -> gitStorageService.initBareRepository(VALID_RID))
                .isInstanceOf(ResourceConflictException.class);

        gitStorageService.deleteRepository(VALID_RID);
        assertThat(Files.exists(repoPath)).isFalse();
        assertThat(gitStorageService.repositoryExists(VALID_RID)).isFalse();
    }

    @Test
    void rejectsPathTraversalAndInvalidRid() {
        assertThatThrownBy(() -> gitStorageService.resolveSafeRepoPath("../escape"))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> gitStorageService.initBareRepository("not-a-rid"))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void updatesAndListsPeerNamespacedRefs() throws Exception {
        Path repoPath = gitStorageService.initBareRepository(VALID_RID);

        // Insert a real empty tree + commit into the bare repository so updateNamespacedRef can point to it.
        String commitHex;
        try (Repository repo = new FileRepositoryBuilder()
                .setGitDir(repoPath.toFile())
                .setBare()
                .setMustExist(true)
                .build();
             ObjectInserter inserter = repo.newObjectInserter()) {
            ObjectId treeId = inserter.insert(Constants.OBJ_TREE, new byte[0]);
            CommitBuilder cb = new CommitBuilder();
            cb.setTreeId(treeId);
            PersonIdent author = new PersonIdent("PeerForge", "peer@peerforge.local");
            cb.setAuthor(author);
            cb.setCommitter(author);
            cb.setMessage("initial commit\n");
            ObjectId commitId = inserter.insert(cb);
            inserter.flush();
            commitHex = commitId.getName();
        }

        gitStorageService.updateNamespacedRef(VALID_RID, PEER_A, "refs/heads/main", commitHex);
        gitStorageService.updateNamespacedRef(VALID_RID, PEER_B, "dev", commitHex);

        List<GitRefInfo> allRefs = gitStorageService.listRefs(VALID_RID, null);
        assertThat(allRefs).containsExactly(
                new GitRefInfo(PEER_A, "refs/heads/main", commitHex),
                new GitRefInfo(PEER_B, "refs/heads/dev", commitHex)
        );

        List<GitRefInfo> peerARefs = gitStorageService.listRefs(VALID_RID, PEER_A);
        assertThat(peerARefs).containsExactly(new GitRefInfo(PEER_A, "refs/heads/main", commitHex));

        // Verify invalid ref names / missing objects are rejected.
        assertThatThrownBy(() -> gitStorageService.updateNamespacedRef(VALID_RID, PEER_A, "../bad", commitHex))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> gitStorageService.updateNamespacedRef(VALID_RID, PEER_A, "main", "0".repeat(40)))
                .isInstanceOf(InvalidRequestException.class);
    }
}
