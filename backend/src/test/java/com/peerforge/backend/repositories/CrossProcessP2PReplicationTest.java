package com.peerforge.backend.repositories;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.peerforge.backend.git.GitPackService;
import com.peerforge.backend.git.GitStorageService;
import com.peerforge.backend.git.StorageProperties;
import com.peerforge.backend.p2p.GitTransferBackendServer;
import com.peerforge.backend.p2p.GrpcP2PClient;
import com.peerforge.backend.p2p.P2PProperties;
import com.peerforge.backend.p2p.grpc.RepositoryAnnouncementEvent;
import com.peerforge.backend.repositories.identity.RepositoryIdService;
import com.peerforge.backend.repositories.sigref.SigRefService;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.TreeFormatter;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CrossProcessP2PReplicationTest {

    @TempDir
    Path tempDir;

    @Test
    void replicatesGitRepoEndToEndAcrossTwoLiveGoAndJavaNodes() throws Exception {
        Path p2pNodeDir = Path.of("").toAbsolutePath().normalize().getParent().resolve("p2p-node");
        Assumptions.assumeTrue(Files.isDirectory(p2pNodeDir), "p2p-node directory not found");

        String goExe = resolveGoExecutable();
        Assumptions.assumeTrue(goExe != null, "Go toolchain not available on host");

        // Build p2p-node binary into target/test-bin so Windows does not lock @TempDir cleanup.
        String binName = System.getProperty("os.name").toLowerCase().contains("win") ? "p2p-node.exe" : "p2p-node";
        Path testBinDir = Path.of("target", "test-bin").toAbsolutePath();
        Files.createDirectories(testBinDir);
        Path nodeBin = testBinDir.resolve(binName);
        Process buildProc = new ProcessBuilder(goExe, "build", "-o", nodeBin.toString(), "./cmd/node")
                .directory(p2pNodeDir.toFile())
                .redirectErrorStream(true)
                .start();
        String buildOutput = new String(buildProc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(buildProc.waitFor(90, TimeUnit.SECONDS)).isTrue();
        assertThat(buildProc.exitValue()).withFailMessage("go build failed: %s", buildOutput).isEqualTo(0);

        int grpcPortA = findFreePort();
        int backendPortA = findFreePort();
        int grpcPortB = findFreePort();
        int backendPortB = findFreePort();

        Process procA = null;
        Process procB = null;
        GrpcP2PClient clientA = null;
        GrpcP2PClient clientB = null;
        GitTransferBackendServer backendA = null;
        GitTransferBackendServer backendB = null;

        try {
            // 1. Start Go Node A
            procA = new ProcessBuilder(
                    nodeBin.toString(),
                    "--key-path", tempDir.resolve("node-a.key").toString(),
                    "--listen", "/ip4/127.0.0.1/tcp/0",
                    "--dht-mode", "server",
                    "--discovery-interval", "500ms",
                    "--announcement-interval", "1s",
                    "--grpc-addr", "127.0.0.1:" + grpcPortA,
                    "--git-backend-addr", "127.0.0.1:" + backendPortA
            ).redirectErrorStream(true).start();

            String addrA = waitForListenAddr(procA);
            assertThat(addrA).contains("/p2p/");

            // 2. Start Go Node B bootstrapping to Node A
            procB = new ProcessBuilder(
                    nodeBin.toString(),
                    "--key-path", tempDir.resolve("node-b.key").toString(),
                    "--listen", "/ip4/127.0.0.1/tcp/0",
                    "--dht-mode", "server",
                    "--bootstrap", addrA,
                    "--discovery-interval", "500ms",
                    "--announcement-interval", "1s",
                    "--grpc-addr", "127.0.0.1:" + grpcPortB,
                    "--git-backend-addr", "127.0.0.1:" + backendPortB
            ).redirectErrorStream(true).start();
            waitForListenAddr(procB);

            // 3. Wire Java Services for Peer A and Peer B
            ObjectMapper mapper = new ObjectMapper();
            RepositoryIdService ridService = new RepositoryIdService(mapper);

            P2PProperties p2pPropsA = new P2PProperties();
            p2pPropsA.setEnabled(true);
            p2pPropsA.setNodeGrpcAddr("127.0.0.1:" + grpcPortA);
            p2pPropsA.setGitBackendAddr("127.0.0.1:" + backendPortA);
            clientA = new GrpcP2PClient(p2pPropsA);

            P2PProperties p2pPropsB = new P2PProperties();
            p2pPropsB.setEnabled(true);
            p2pPropsB.setNodeGrpcAddr("127.0.0.1:" + grpcPortB);
            p2pPropsB.setGitBackendAddr("127.0.0.1:" + backendPortB);
            clientB = new GrpcP2PClient(p2pPropsB);

            String peerIdA = clientA.getNodeInfo().peerId();
            // Wait for Node B to connect to Node A and form GossipSub mesh.
            long deadline = System.currentTimeMillis() + 10_000;
            while (System.currentTimeMillis() < deadline) {
                if (clientB.getNodeInfo().connectedPeers().contains(peerIdA)) {
                    break;
                }
                Thread.sleep(100);
            }
            assertThat(clientB.getNodeInfo().connectedPeers()).contains(peerIdA);
            Thread.sleep(400);

            StorageProperties storagePropsA = new StorageProperties();
            storagePropsA.setRepositoriesDir(tempDir.resolve("repos-a"));
            GitStorageService storageA = new GitStorageService(storagePropsA, ridService);
            GitPackService packA = new GitPackService(storageA);
            SigRefService sigRefA = new SigRefService(mapper, ridService, storageA);

            StorageProperties storagePropsB = new StorageProperties();
            storagePropsB.setRepositoriesDir(tempDir.resolve("repos-b"));
            GitStorageService storageB = new GitStorageService(storagePropsB, ridService);
            GitPackService packB = new GitPackService(storageB);
            SigRefService sigRefB = new SigRefService(mapper, ridService, storageB);

            backendA = new GitTransferBackendServer(p2pPropsA, clientA, packA, sigRefA);
            backendA.start();
            backendB = new GitTransferBackendServer(p2pPropsB, clientB, packB, sigRefB);
            backendB.start();

            // 4. Create repository + commit on Peer A
            String rid = "f".repeat(64);
            Path repoPathA = storageA.initBareRepository(rid);
            String commitHex;
            try (Repository repo = new FileRepositoryBuilder().setGitDir(repoPathA.toFile()).setBare().setMustExist(true).build();
                 ObjectInserter inserter = repo.newObjectInserter()) {
                ObjectId blobId = inserter.insert(Constants.OBJ_BLOB, "peerforge live replication\n".getBytes(StandardCharsets.UTF_8));
                TreeFormatter tf = new TreeFormatter();
                tf.append("README.md", FileMode.REGULAR_FILE, blobId);
                ObjectId treeId = inserter.insert(tf);

                CommitBuilder cb = new CommitBuilder();
                cb.setTreeId(treeId);
                PersonIdent author = new PersonIdent("PeerA", "peera@peerforge.local");
                cb.setAuthor(author);
                cb.setCommitter(author);
                cb.setMessage("live cross-process commit\n");
                commitHex = inserter.insert(cb).getName();
                inserter.flush();
            }
            storageA.updateNamespacedRef(rid, peerIdA, "refs/heads/main", commitHex);

            RepositoryMetadataStore metaA = mock(RepositoryMetadataStore.class);
            when(metaA.existsById(rid)).thenReturn(true);
            RepositoryPeerStore peerStoreA = mock(RepositoryPeerStore.class);
            when(peerStoreA.findByRidAndPeerId(anyString(), anyString())).thenReturn(Optional.empty());
            when(peerStoreA.save(any())).thenAnswer(inv -> inv.getArgument(0));
            ReplicationService repA = new ReplicationService(ridService, storageA, packA, sigRefA, metaA, peerStoreA, clientA);

            RepositoryMetadataStore metaB = mock(RepositoryMetadataStore.class);
            when(metaB.existsById(rid)).thenReturn(false).thenReturn(true);
            when(metaB.save(any())).thenAnswer(inv -> inv.getArgument(0));
            RepositoryPeerStore peerStoreB = mock(RepositoryPeerStore.class);
            when(peerStoreB.findByRidAndPeerId(anyString(), anyString())).thenReturn(Optional.empty());
            when(peerStoreB.save(any())).thenAnswer(inv -> inv.getArgument(0));
            ReplicationService repB = new ReplicationService(ridService, storageB, packB, sigRefB, metaB, peerStoreB, clientB);

            // 5. Peer B subscribes to GossipSub repository announcements, Peer A announces
            CompletableFuture<RepositoryAnnouncementEvent> annFuture = new CompletableFuture<>();
            final GrpcP2PClient finalClientB = clientB;
            Thread streamThread = new Thread(() -> {
                try {
                    finalClientB.streamAnnouncements(ev -> {
                        if (rid.equals(ev.getRid()) && peerIdA.equals(ev.getSenderPeerId())) {
                            annFuture.complete(ev);
                        }
                    });
                } catch (Exception ignored) {
                }
            }, "test-repo-ann-stream");
            streamThread.setDaemon(true);
            streamThread.start();
            Thread.sleep(200);

            repA.announceRepository(rid);
            RepositoryAnnouncementEvent received = annFuture.get(8, TimeUnit.SECONDS);

            // 6. Peer B fetches packfile + sigref over libp2p /peerforge/git/1.0.0 and ingests into bare repo
            ReplicationService.SyncResult sync = repB.syncRepository(received.getRid(), received.getSenderPeerId());
            assertThat(sync.refsUpdated()).isEqualTo(1);

            // 7. Verify exact commit message and README.md content in Peer B's bare repo
            Path repoPathB = storageB.resolveSafeRepoPath(rid);
            try (Repository repoB = new FileRepositoryBuilder().setGitDir(repoPathB.toFile()).setBare().setMustExist(true).build();
                 RevWalk rw = new RevWalk(repoB)) {
                RevCommit commit = rw.parseCommit(ObjectId.fromString(commitHex));
                assertThat(commit.getFullMessage()).isEqualTo("live cross-process commit\n");
                try (TreeWalk tw = TreeWalk.forPath(repoB, "README.md", commit.getTree())) {
                    assertThat(tw).isNotNull();
                    byte[] content = repoB.open(tw.getObjectId(0)).getBytes();
                    assertThat(new String(content, StandardCharsets.UTF_8)).isEqualTo("peerforge live replication\n");
                }
            }
        } finally {
            if (backendA != null) backendA.stop();
            if (backendB != null) backendB.stop();
            if (clientA != null) clientA.shutdown();
            if (clientB != null) clientB.shutdown();
            if (procA != null) {
                procA.destroyForcibly();
                procA.waitFor(5, TimeUnit.SECONDS);
            }
            if (procB != null) {
                procB.destroyForcibly();
                procB.waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    private static String waitForListenAddr(Process proc) throws Exception {
        BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));
        long deadline = System.currentTimeMillis() + 10_000;
        boolean nextIsAddr = false;
        while (System.currentTimeMillis() < deadline) {
            String line = reader.readLine();
            if (line == null) {
                break;
            }
            if (line.trim().equals("Listening on:")) {
                nextIsAddr = true;
                continue;
            }
            if (nextIsAddr && line.contains("/p2p/")) {
                return line.trim();
            }
        }
        throw new IllegalStateException("Timed out waiting for p2p-node listening address");
    }

    private static int findFreePort() throws Exception {
        try (ServerSocket ss = new ServerSocket(0)) {
            return ss.getLocalPort();
        }
    }

    private static String resolveGoExecutable() {
        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData != null) {
            Path candidate = Path.of(localAppData, "Programs", "Go", "bin", "go.exe");
            if (Files.isExecutable(candidate)) {
                return candidate.toString();
            }
        }
        Path programFiles = Path.of("C:\\Program Files\\Go\\bin\\go.exe");
        if (Files.isExecutable(programFiles)) {
            return programFiles.toString();
        }
        return "go";
    }
}
