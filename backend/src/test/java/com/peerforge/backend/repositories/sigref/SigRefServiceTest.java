package com.peerforge.backend.repositories.sigref;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.peerforge.backend.common.InvalidRequestException;
import com.peerforge.backend.git.GitStorageService;
import com.peerforge.backend.git.StorageProperties;
import com.peerforge.backend.repositories.identity.RepositoryIdService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigInteger;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.EdECPublicKey;
import java.security.spec.NamedParameterSpec;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SigRefServiceTest {

    private static final String RID = "a".repeat(64);
    private static final String OID = "b".repeat(40);
    private static final String BASE58 = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz";

    @TempDir
    Path tempDir;

    private SigRefService sigRefService;
    private GitStorageService gitStorageService;

    @BeforeEach
    void setUp() {
        ObjectMapper mapper = new ObjectMapper();
        RepositoryIdService ridService = new RepositoryIdService(mapper);
        StorageProperties props = new StorageProperties();
        props.setRepositoriesDir(tempDir);
        gitStorageService = new GitStorageService(props, ridService);
        sigRefService = new SigRefService(mapper, ridService, gitStorageService);
    }

    @Test
    void createsVerifiesStoresAndRejectsTamperedSigRef() throws Exception {
        KeyPair kp = generateEd25519KeyPair();
        String peerId = toLibp2pPeerId((EdECPublicKey) kp.getPublic());
        gitStorageService.initBareRepository(RID);

        SignedRefInventory inv = sigRefService.createAndSign(
                RID,
                peerId,
                Map.of("refs/heads/main", OID),
                payload -> sign(kp.getPrivate(), payload)
        );

        sigRefService.verify(inv, RID, peerId, Optional.empty());
        sigRefService.storeInRepo(RID, inv);

        Optional<SignedRefInventory> loaded = sigRefService.loadFromRepo(RID, peerId);
        assertThat(loaded).isPresent();
        assertThat(loaded.get().refs()).containsEntry("refs/heads/main", OID);

        // Tampered ref OID must fail signature verification.
        SignedRefInventory tampered = new SignedRefInventory(
                inv.version(), inv.rid(), inv.peerId(), inv.timestamp(), inv.nonce(),
                Map.of("refs/heads/main", "c".repeat(40)), inv.signature());
        assertThatThrownBy(() -> sigRefService.verify(tampered, RID, peerId, Optional.empty()))
                .isInstanceOf(InvalidRequestException.class);

        // Wrong peerId must fail.
        KeyPair otherKp = generateEd25519KeyPair();
        String otherPeerId = toLibp2pPeerId((EdECPublicKey) otherKp.getPublic());
        assertThatThrownBy(() -> sigRefService.verify(inv, RID, otherPeerId, Optional.empty()))
                .isInstanceOf(InvalidRequestException.class);

        // Stale timestamp relative to previous inventory must fail.
        SignedRefInventory older = new SignedRefInventory(
                inv.version(), inv.rid(), inv.peerId(), inv.timestamp() - 10, inv.nonce(),
                inv.refs(), inv.signature());
        assertThatThrownBy(() -> sigRefService.verify(older, RID, peerId, loaded))
                .isInstanceOf(InvalidRequestException.class);
    }

    static KeyPair generateEd25519KeyPair() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
        kpg.initialize(NamedParameterSpec.ED25519);
        return kpg.generateKeyPair();
    }

    static byte[] sign(PrivateKey priv, byte[] payload) {
        try {
            Signature sig = Signature.getInstance("Ed25519");
            sig.initSign(priv);
            sig.update(payload);
            return sig.sign();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    static String toLibp2pPeerId(EdECPublicKey pub) {
        byte[] raw = new byte[32];
        byte[] yBytes = pub.getPoint().getY().toByteArray();
        // Copy yBytes (big-endian) reversed into little-endian raw[0..31].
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
        return encodeBase58(multihash);
    }

    private static String encodeBase58(byte[] input) {
        int zeros = 0;
        while (zeros < input.length && input[zeros] == 0) {
            zeros++;
        }
        BigInteger num = new BigInteger(1, input);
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
