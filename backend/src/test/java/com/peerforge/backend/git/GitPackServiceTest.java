package com.peerforge.backend.git;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.peerforge.backend.repositories.identity.RepositoryIdService;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.TreeFormatter;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GitPackServiceTest {

    private static final String RID = "a".repeat(64);
    private static final String PEER_A = "12D3KooWG6eQWbVMG28MyvuZtCHDRGVPwrQytNQAJDTt1SigYKNd";

    @TempDir
    Path tempDirA;

    @TempDir
    Path tempDirB;

    @Test
    void exportsAndImportsPackfileBetweenTwoBareRepos() throws Exception {
        RepositoryIdService ridService = new RepositoryIdService(new ObjectMapper());

        StorageProperties propsA = new StorageProperties();
        propsA.setRepositoriesDir(tempDirA);
        GitStorageService storageA = new GitStorageService(propsA, ridService);
        GitPackService packA = new GitPackService(storageA);

        StorageProperties propsB = new StorageProperties();
        propsB.setRepositoriesDir(tempDirB);
        GitStorageService storageB = new GitStorageService(propsB, ridService);
        GitPackService packB = new GitPackService(storageB);

        Path repoPathA = storageA.initBareRepository(RID);
        storageB.initBareRepository(RID);

        String commitHex;
        try (Repository repo = new FileRepositoryBuilder().setGitDir(repoPathA.toFile()).setBare().setMustExist(true).build();
             ObjectInserter inserter = repo.newObjectInserter()) {
            ObjectId blobId = inserter.insert(Constants.OBJ_BLOB, "hello peerforge\n".getBytes(StandardCharsets.UTF_8));
            TreeFormatter tf = new TreeFormatter();
            tf.append("README.md", org.eclipse.jgit.lib.FileMode.REGULAR_FILE, blobId);
            ObjectId treeId = inserter.insert(tf);

            CommitBuilder cb = new CommitBuilder();
            cb.setTreeId(treeId);
            PersonIdent author = new PersonIdent("Alice", "alice@peerforge.local");
            cb.setAuthor(author);
            cb.setCommitter(author);
            cb.setMessage("feat: initial commit\n");
            ObjectId commitId = inserter.insert(cb);
            inserter.flush();
            commitHex = commitId.getName();
        }

        storageA.updateNamespacedRef(RID, PEER_A, "refs/heads/main", commitHex);

        byte[] packBytes = packA.exportPack(RID, List.of("refs/namespaces/" + PEER_A + "/refs/heads/main"), List.of());
        assertThat(packBytes).isNotEmpty();

        packB.importPack(RID, packBytes);
        packB.verifyObjectsExist(RID, List.of(commitHex));
        storageB.updateNamespacedRef(RID, PEER_A, "refs/heads/main", commitHex);

        // Read back the exact commit message and README.md content from Peer B's bare repo.
        Path repoPathB = storageB.resolveSafeRepoPath(RID);
        try (Repository repoB = new FileRepositoryBuilder().setGitDir(repoPathB.toFile()).setBare().setMustExist(true).build();
             RevWalk rw = new RevWalk(repoB)) {
            RevCommit commit = rw.parseCommit(ObjectId.fromString(commitHex));
            assertThat(commit.getFullMessage()).isEqualTo("feat: initial commit\n");

            try (TreeWalk tw = TreeWalk.forPath(repoB, "README.md", commit.getTree())) {
                assertThat(tw).isNotNull();
                byte[] content = repoB.open(tw.getObjectId(0)).getBytes();
                assertThat(new String(content, StandardCharsets.UTF_8)).isEqualTo("hello peerforge\n");
            }
        }
    }
}
