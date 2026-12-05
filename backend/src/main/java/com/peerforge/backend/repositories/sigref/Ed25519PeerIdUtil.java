package com.peerforge.backend.repositories.sigref;

import com.peerforge.backend.common.InvalidRequestException;

import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.EdECPoint;
import java.security.spec.EdECPublicKeySpec;
import java.security.spec.NamedParameterSpec;
import java.util.Arrays;

/**
 * Extracts Ed25519 public keys from standard libp2p base58btc Peer IDs (12D3KooW...)
 * and verifies Ed25519 signatures natively using Java 17 JCA.
 */
public final class Ed25519PeerIdUtil {

    private static final String BASE58_ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz";
    private static final int[] BASE58_INDEX = new int[128];

    static {
        Arrays.fill(BASE58_INDEX, -1);
        for (int i = 0; i < BASE58_ALPHABET.length(); i++) {
            BASE58_INDEX[BASE58_ALPHABET.charAt(i)] = i;
        }
    }

    private Ed25519PeerIdUtil() {
    }

    public static byte[] extractRawEd25519PublicKey(String peerId) {
        if (peerId == null || peerId.isBlank()) {
            throw new InvalidRequestException("Peer ID must not be blank");
        }
        byte[] decoded = decodeBase58(peerId);
        // Standard libp2p Ed25519 Peer ID:
        // [0]=0x00 (identity multihash), [1]=0x24 (36 bytes),
        // [2..3]=0x08 0x01 (protobuf KeyType=Ed25519),
        // [4..5]=0x12 0x20 (protobuf Data len=32),
        // [6..38]=32-byte raw Ed25519 public key.
        if (decoded.length != 38
                || decoded[0] != 0x00
                || decoded[1] != 0x24
                || decoded[2] != 0x08
                || decoded[3] != 0x01
                || decoded[4] != 0x12
                || decoded[5] != 0x20) {
            throw new InvalidRequestException("Peer ID does not contain an inline Ed25519 public key: " + peerId);
        }
        return Arrays.copyOfRange(decoded, 6, 38);
    }

    public static boolean verifyEd25519Signature(String peerId, byte[] payload, byte[] signatureBytes) {
        if (payload == null || signatureBytes == null || signatureBytes.length != 64) {
            return false;
        }
        byte[] rawPub = extractRawEd25519PublicKey(peerId);
        try {
            PublicKey publicKey = toJavaEd25519PublicKey(rawPub);
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(publicKey);
            verifier.update(payload);
            return verifier.verify(signatureBytes);
        } catch (GeneralSecurityException e) {
            return false;
        }
    }

    private static PublicKey toJavaEd25519PublicKey(byte[] raw32) throws GeneralSecurityException {
        boolean xOdd = (raw32[31] & 0x80) != 0;
        byte[] reversed = new byte[32];
        for (int i = 0; i < 32; i++) {
            reversed[i] = raw32[31 - i];
        }
        reversed[0] = (byte) (reversed[0] & 0x7F);
        BigInteger y = new BigInteger(1, reversed);
        EdECPoint point = new EdECPoint(xOdd, y);
        EdECPublicKeySpec spec = new EdECPublicKeySpec(NamedParameterSpec.ED25519, point);
        return KeyFactory.getInstance("Ed25519").generatePublic(spec);
    }

    static byte[] decodeBase58(String input) {
        if (input.isEmpty()) {
            throw new InvalidRequestException("Empty base58 string");
        }
        int zeros = 0;
        while (zeros < input.length() && input.charAt(zeros) == '1') {
            zeros++;
        }

        byte[] input58 = new byte[input.length()];
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            int digit = c < 128 ? BASE58_INDEX[c] : -1;
            if (digit < 0) {
                throw new InvalidRequestException("Invalid base58 character in Peer ID");
            }
            input58[i] = (byte) digit;
        }

        byte[] decoded = new byte[input.length()];
        int outputStart = decoded.length;
        for (int inputStart = zeros; inputStart < input58.length; ) {
            int remainder = 0;
            for (int i = inputStart; i < input58.length; i++) {
                int digit = input58[i] & 0xFF;
                int temp = remainder * 58 + digit;
                input58[i] = (byte) (temp / 256);
                remainder = temp % 256;
            }
            if (input58[inputStart] == 0) {
                inputStart++;
            }
            decoded[--outputStart] = (byte) remainder;
        }
        while (outputStart < decoded.length && decoded[outputStart] == 0) {
            outputStart++;
        }
        return Arrays.copyOfRange(decoded, outputStart - zeros, decoded.length);
    }
}
