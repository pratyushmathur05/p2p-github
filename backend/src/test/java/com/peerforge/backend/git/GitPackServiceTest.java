package com.peerforge.backend.git;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.peerforge.backend.p2p.GitTransferBackendServer;
import com.peerforge.backend.p2p.P2PClient;
import com.peerforge.backend.p2p.P2PProperties;
import com.peerforge.backend.p2p.grpc.GitPackChunk;
import com.peerforge.backend.p2p.grpc.GitTransferBackendGrpc;
import com.peerforge.backend.p2p.grpc.ServeGitPackRequest;
import com.peerforge.backend.repositories.identity.RepositoryIdService;
import com.peerforge.backend.repositories.sigref.SigRefService;
import com.peerforge.backend.repositories.sigref.SignedRefInventory;
import io.grpc.ManagedChannel;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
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

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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

    @Test
    void streamsMultiChunkPackfileThroughGitTransferBackendServer() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RepositoryIdService ridService = new RepositoryIdService(mapper);

        StorageProperties propsA = new StorageProperties();
        propsA.setRepositoriesDir(tempDirA);
        GitStorageService storageA = new GitStorageService(propsA, ridService);
        GitPackService packA = new GitPackService(storageA);
        SigRefService sigRefA = new SigRefService(mapper, ridService, storageA);

        StorageProperties propsB = new StorageProperties();
        propsB.setRepositoriesDir(tempDirB);
        GitStorageService storageB = new GitStorageService(propsB, ridService);
        GitPackService packB = new GitPackService(storageB);

        Path repoPathA = storageA.initBareRepository(RID);
        storageB.initBareRepository(RID);

        String commitHex;
        try (Repository repo = new FileRepositoryBuilder().setGitDir(repoPathA.toFile()).setBare().setMustExist(true).build();
             ObjectInserter inserter = repo.newObjectInserter()) {
            ObjectId blobId = inserter.insert(Constants.OBJ_BLOB, "chunked payload ".repeat(100).getBytes(StandardCharsets.UTF_8));
            TreeFormatter tf = new TreeFormatter();
            tf.append("BIG.txt", org.eclipse.jgit.lib.FileMode.REGULAR_FILE, blobId);
            CommitBuilder cb = new CommitBuilder();
            cb.setTreeId(inserter.insert(tf));
            PersonIdent author = new PersonIdent("Alice", "alice@peerforge.local");
            cb.setAuthor(author);
            cb.setCommitter(author);
            cb.setMessage("feat: multi-chunk test\n");
            commitHex = inserter.insert(cb).getName();
            inserter.flush();
        }

        storageA.updateNamespacedRef(RID, PEER_A, "refs/heads/main", commitHex);
        SignedRefInventory inv = sigRefA.createAndSign(RID, PEER_A, Map.of("refs/heads/main", commitHex), p -> new byte[64]);
        sigRefA.storeInRepo(RID, inv);

        P2PClient p2pMock = mock(P2PClient.class);
        when(p2pMock.getNodeInfo()).thenReturn(new P2PClient.NodeInfo(PEER_A, List.of(), List.of(), new byte[32]));

        P2PProperties p2pProps = new P2PProperties();
        p2pProps.setGitBackendAddr("127.0.0.1:0");

        GitTransferBackendServer server = new GitTransferBackendServer(p2pProps, p2pMock, packA, sigRefA, 64);
        server.start();
        ManagedChannel channel = NettyChannelBuilder.forAddress("127.0.0.1", server.getBoundPort()).usePlaintext().build();
        Path streamedTemp = Files.createTempFile("chunk-test-", ".pack");
        try {
            GitTransferBackendGrpc.GitTransferBackendBlockingStub stub = GitTransferBackendGrpc.newBlockingStub(channel);
            Iterator<GitPackChunk> chunks = stub.serveGitPack(ServeGitPackRequest.newBuilder()
                    .setRequesterPeerId(PEER_A)
                    .setRid(RID)
                    .addWantRefs("refs/namespaces/" + PEER_A + "/refs/heads/main")
                    .build());

            int dataChunkCount = 0;
            byte[] receivedSigRef = null;
            try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(streamedTemp))) {
                while (chunks.hasNext()) {
                    GitPackChunk chunk = chunks.next();
                    if (!chunk.getSigrefJson().isEmpty()) {
                        receivedSigRef = chunk.getSigrefJson().toByteArray();
                    }
                    if (!chunk.getData().isEmpty()) {
                        dataChunkCount++;
                        chunk.getData().writeTo(out);
                    }
                }
            }

            assertThat(receivedSigRef).isNotEmpty();
            assertThat(dataChunkCount).isGreaterThanOrEqualTo(3);

            try (InputStream in = new BufferedInputStream(Files.newInputStream(streamedTemp))) {
                packB.importPack(RID, in);
            }
            packB.verifyObjectsExist(RID, List.of(commitHex));
        } finally {
            Files.deleteIfExists(streamedTemp);
            channel.shutdownNow();
            server.stop();
        }
    }
}
