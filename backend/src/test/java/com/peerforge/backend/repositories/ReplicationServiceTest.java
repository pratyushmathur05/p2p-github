package com.peerforge.backend.repositories;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.peerforge.backend.common.InvalidRequestException;
import com.peerforge.backend.git.GitPackService;
import com.peerforge.backend.git.GitRefInfo;
import com.peerforge.backend.git.GitStorageService;
import com.peerforge.backend.git.StorageProperties;
import com.peerforge.backend.p2p.P2PClient;
import com.peerforge.backend.repositories.identity.RepositoryIdService;
import com.peerforge.backend.repositories.sigref.SigRefService;
import com.peerforge.backend.repositories.sigref.SignedRefInventory;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.EdECPublicKey;
import java.security.spec.NamedParameterSpec;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReplicationServiceTest {

    private static final String BASE58 = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz";
    private static final String RID = "d".repeat(64);

    @TempDir
    Path tempDirA;

    @TempDir
    Path tempDirB;

    @Test
    void announcesAndReplicatesRepositoryWithSigRefVerification() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
        kpg.initialize(NamedParameterSpec.ED25519);
        KeyPair kpA = kpg.generateKeyPair();
        String peerA = toPeerId((EdECPublicKey) kpA.getPublic());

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
        SigRefService sigRefB = new SigRefService(mapper, ridService, storageB);

        // Initialize repo + commit on Peer A.
        Path repoPathA = storageA.initBareRepository(RID);
        String commitHex;
        try (Repository repo = new FileRepositoryBuilder().setGitDir(repoPathA.toFile()).setBare().setMustExist(true).build();
             ObjectInserter inserter = repo.newObjectInserter()) {
            ObjectId treeId = inserter.insert(Constants.OBJ_TREE, new byte[0]);
            CommitBuilder cb = new CommitBuilder();
            cb.setTreeId(treeId);
            PersonIdent author = new PersonIdent("Alice", "alice@peerforge.local");
            cb.setAuthor(author);
            cb.setCommitter(author);
            cb.setMessage("replicated commit\n");
            commitHex = inserter.insert(cb).getName();
            inserter.flush();
        }
        storageA.updateNamespacedRef(RID, peerA, "refs/heads/main", commitHex);

        RepositoryMetadataStore metaStoreA = mock(RepositoryMetadataStore.class);
        when(metaStoreA.existsById(RID)).thenReturn(true);
        RepositoryPeerStore peerStoreA = mock(RepositoryPeerStore.class);
        when(peerStoreA.findByRidAndPeerId(anyString(), anyString())).thenReturn(Optional.empty());
        when(peerStoreA.save(any())).thenAnswer(inv -> inv.getArgument(0));

        P2PClient clientA = new P2PClient() {
            @Override
            public NodeInfo getNodeInfo() {
                return new NodeInfo(peerA, List.of(), List.of(), new byte[32]);
            }

            @Override
            public byte[] signPayload(byte[] payload) {
                try {
                    Signature s = Signature.getInstance("Ed25519");
                    s.initSign(kpA.getPrivate());
                    s.update(payload);
                    return s.sign();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }

            @Override
            public void publishRepositoryAnnouncement(String rid, String refsDigest) {
            }

            @Override
            public FetchedPackFile fetchGitPackStream(String targetPeerId, String rid, List<String> wantRefs, List<String> haveOids) {
                throw new UnsupportedOperationException();
            }
        };

        ReplicationService repA = new ReplicationService(
                ridService, storageA, packA, sigRefA, metaStoreA, peerStoreA, clientA);
        ReplicationService.AnnounceResult ann = repA.announceRepository(RID);
        assertThat(ann.refCount()).isEqualTo(1);

        // Peer B syncs from Peer A.
        RepositoryMetadataStore metaStoreB = mock(RepositoryMetadataStore.class);
        when(metaStoreB.existsById(RID)).thenReturn(false).thenReturn(true);
        when(metaStoreB.save(any())).thenAnswer(inv -> inv.getArgument(0));
        RepositoryPeerStore peerStoreB = mock(RepositoryPeerStore.class);
        when(peerStoreB.findByRidAndPeerId(anyString(), anyString())).thenReturn(Optional.empty());
        when(peerStoreB.save(any())).thenAnswer(inv -> inv.getArgument(0));

        P2PClient clientB = new P2PClient() {
            @Override
            public NodeInfo getNodeInfo() {
                return new NodeInfo(peerA, List.of(), List.of(peerA), new byte[32]);
            }

            @Override
            public byte[] signPayload(byte[] payload) {
                return new byte[64];
            }

            @Override
            public void publishRepositoryAnnouncement(String rid, String refsDigest) {
            }

            @Override
            public FetchedPackFile fetchGitPackStream(String targetPeerId, String rid, List<String> wantRefs, List<String> haveOids) {
                try {
                    byte[] pack = packA.exportPack(rid, wantRefs, haveOids);
                    Path tmp = Files.createTempFile("test-pack-", ".pack");
                    Files.write(tmp, pack);
                    SignedRefInventory inv = sigRefA.loadFromRepo(rid, peerA).orElseThrow();
                    return new FetchedPackFile(tmp, sigRefA.serialize(inv));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        };

        ReplicationService repB = new ReplicationService(
                ridService, storageB, packB, sigRefB, metaStoreB, peerStoreB, clientB);
        ReplicationService.SyncResult sync = repB.syncRepository(RID, peerA);

        assertThat(sync.syncedPeers()).containsExactly(peerA);
        assertThat(sync.refsUpdated()).isEqualTo(1);
        List<GitRefInfo> refsOnB = storageB.listRefs(RID, peerA);
        assertThat(refsOnB).containsExactly(new GitRefInfo(peerA, "refs/heads/main", commitHex));
        assertThat(sigRefB.loadFromRepo(RID, peerA)).isPresent();

        // Tampered sigref must be rejected before updating refs.
        P2PClient tamperedClient = new P2PClient() {
            @Override
            public NodeInfo getNodeInfo() {
                return clientB.getNodeInfo();
            }

            @Override
            public byte[] signPayload(byte[] payload) {
                return new byte[64];
            }

            @Override
            public void publishRepositoryAnnouncement(String rid, String refsDigest) {
            }

            @Override
            public FetchedPackFile fetchGitPackStream(String targetPeerId, String rid, List<String> wantRefs, List<String> haveOids) {
                try (FetchedPackFile fp = clientB.fetchGitPackStream(targetPeerId, rid, wantRefs, haveOids)) {
                    Path tmp = Files.createTempFile("test-tampered-", ".pack");
                    Files.copy(fp.packfile(), tmp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    byte[] badSigRef = new String(fp.sigrefJson()).replace(commitHex, "e".repeat(40)).getBytes();
                    return new FetchedPackFile(tmp, badSigRef);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        };
        ReplicationService repTampered = new ReplicationService(
                ridService, storageB, packB, sigRefB, metaStoreB, peerStoreB, tamperedClient);
        assertThatThrownBy(() -> repTampered.syncRepository(RID, peerA))
                .isInstanceOf(InvalidRequestException.class);

        // Non-fast-forward branch rewrite must be rejected when allowForcePush=false, keeping existing ref intact.
        String divergentCommitHex;
        try (Repository repo = new FileRepositoryBuilder().setGitDir(repoPathA.toFile()).setBare().setMustExist(true).build();
             ObjectInserter inserter = repo.newObjectInserter()) {
            ObjectId treeId = inserter.insert(Constants.OBJ_TREE, new byte[0]);
            CommitBuilder cb = new CommitBuilder();
            cb.setTreeId(treeId);
            PersonIdent author = new PersonIdent("Alice", "alice@peerforge.local");
            cb.setAuthor(author);
            cb.setCommitter(author);
            cb.setMessage("divergent non-ff commit\n");
            divergentCommitHex = inserter.insert(cb).getName();
            inserter.flush();
        }
        storageA.updateNamespacedRef(RID, peerA, "refs/heads/main", divergentCommitHex);
        repA.announceRepository(RID);

        assertThatThrownBy(() -> repB.syncRepository(RID, peerA))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("non-fast-forward");
        assertThat(storageB.listRefs(RID, peerA))
                .containsExactly(new GitRefInfo(peerA, "refs/heads/main", commitHex));
    }

    private static String toPeerId(EdECPublicKey pub) {
        byte[] raw = new byte[32];
        byte[] yBytes = pub.getPoint().getY().toByteArray();
        for (int i = 0; i < Math.min(32, yBytes.length); i++) {
            raw[i] = yBytes[yBytes.length - 1 - i];
        }
        if (pub.getPoint().isXOdd()) {
            raw[31] |= (byte) 0x80;
        }
        byte[] multihash = new byte[38];
        multihash[0] = 0x00;
        multihash[1] = 0x24;
        multihash[2] = 0x08;
        multihash[3] = 0x01;
        multihash[4] = 0x12;
        multihash[5] = 0x20;
        System.arraycopy(raw, 0, multihash, 6, 32);
        int zeros = 0;
        while (zeros < multihash.length && multihash[zeros] == 0) {
            zeros++;
        }
        BigInteger num = new BigInteger(1, multihash);
        StringBuilder sb = new StringBuilder();
        BigInteger base = BigInteger.valueOf(58);
        while (num.compareTo(BigInteger.ZERO) > 0) {
            BigInteger[] divmod = num.divideAndRemainder(base);
            sb.append(BASE58.charAt(divmod[1].intValue()));
            num = divmod[0];
        }
        for (int i = 0; i < zeros; i++) {
            sb.append('1');
        }
        return sb.reverse().toString();
    }
}
