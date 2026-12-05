package com.peerforge.backend.repositories.sigref;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.peerforge.backend.common.InvalidRequestException;
import com.peerforge.backend.git.GitStorageService;
import com.peerforge.backend.repositories.identity.RepositoryIdService;
import org.erdtman.jcs.JsonCanonicalizer;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Pattern;

@Service
public class SigRefService {

    private static final byte[] SIGREF_DOMAIN_PREFIX =
            "peerforge:sigref:v1\0".getBytes(StandardCharsets.UTF_8);
    private static final Pattern OID_PATTERN = Pattern.compile("^[0-9a-f]{40}$");
    private static final Pattern NONCE_PATTERN = Pattern.compile("^[0-9a-f]{32}$");
    private static final HexFormat HEX = HexFormat.of();

    private final ObjectMapper objectMapper;
    private final RepositoryIdService repositoryIdService;
    private final GitStorageService gitStorageService;
    private final SecureRandom secureRandom = new SecureRandom();

    private record UnsignedSigRef(
            @JsonProperty("version") int version,
            @JsonProperty("rid") String rid,
            @JsonProperty("peerId") String peerId,
            @JsonProperty("timestamp") long timestamp,
            @JsonProperty("nonce") String nonce,
            @JsonProperty("refs") Map<String, String> refs
    ) {
    }

    public SigRefService(
            ObjectMapper objectMapper,
            RepositoryIdService repositoryIdService,
            GitStorageService gitStorageService
    ) {
        this.objectMapper = objectMapper;
        this.repositoryIdService = repositoryIdService;
        this.gitStorageService = gitStorageService;
    }

    public SignedRefInventory createAndSign(
            String rid,
            String peerId,
            Map<String, String> refs,
            Function<byte[], byte[]> signer
    ) {
        repositoryIdService.validateRid(rid);
        repositoryIdService.validatePeerId(peerId);
        if (refs == null || refs.isEmpty()) {
            throw new InvalidRequestException("Cannot sign empty reference inventory");
        }

        TreeMap<String, String> sortedRefs = validateAndSortRefs(refs);
        byte[] nonceBytes = new byte[16];
        secureRandom.nextBytes(nonceBytes);
        String nonce = HEX.formatHex(nonceBytes);
        long timestamp = Instant.now().getEpochSecond();

        UnsignedSigRef unsigned = new UnsignedSigRef(
                SignedRefInventory.CURRENT_VERSION, rid, peerId, timestamp, nonce, sortedRefs);
        byte[] signingPayload = buildSigningPayload(unsigned);
        byte[] sigBytes = signer.apply(signingPayload);
        if (sigBytes == null || sigBytes.length != 64) {
            throw new IllegalStateException("Signer returned invalid Ed25519 signature");
        }

        return new SignedRefInventory(
                SignedRefInventory.CURRENT_VERSION,
                rid,
                peerId,
                timestamp,
                nonce,
                sortedRefs,
                Base64.getEncoder().encodeToString(sigBytes)
        );
    }

    public byte[] buildSigningPayload(SignedRefInventory inv) {
        if (inv == null) {
            throw new InvalidRequestException("SignedRefInventory must not be null");
        }
        TreeMap<String, String> sortedRefs = validateAndSortRefs(inv.refs());
        UnsignedSigRef unsigned = new UnsignedSigRef(
                inv.version(), inv.rid(), inv.peerId(), inv.timestamp(), inv.nonce(), sortedRefs);
        return buildSigningPayload(unsigned);
    }

    private byte[] buildSigningPayload(UnsignedSigRef unsigned) {
        try {
            String rawJson = objectMapper.writeValueAsString(unsigned);
            byte[] canonical = new JsonCanonicalizer(rawJson).getEncodedUTF8();
            byte[] out = new byte[SIGREF_DOMAIN_PREFIX.length + canonical.length];
            System.arraycopy(SIGREF_DOMAIN_PREFIX, 0, out, 0, SIGREF_DOMAIN_PREFIX.length);
            System.arraycopy(canonical, 0, out, SIGREF_DOMAIN_PREFIX.length, canonical.length);
            return out;
        } catch (JsonProcessingException e) {
            throw new InvalidRequestException("Failed to serialize sigref", e);
        } catch (IOException e) {
            throw new InvalidRequestException("Failed to canonicalize sigref", e);
        }
    }

    public void verify(SignedRefInventory inv, String expectedRid, String expectedPeerId, Optional<SignedRefInventory> previous) {
        if (inv == null) {
            throw new InvalidRequestException("SignedRefInventory must not be null");
        }
        if (inv.version() != SignedRefInventory.CURRENT_VERSION) {
            throw new InvalidRequestException("Unsupported sigref version: " + inv.version());
        }
        repositoryIdService.validateRid(inv.rid());
        repositoryIdService.validatePeerId(inv.peerId());
        if (expectedRid != null && !expectedRid.equals(inv.rid())) {
            throw new InvalidRequestException("Sigref RID mismatch");
        }
        if (expectedPeerId != null && !expectedPeerId.equals(inv.peerId())) {
            throw new InvalidRequestException("Sigref Peer ID mismatch");
        }
        if (inv.nonce() == null || !NONCE_PATTERN.matcher(inv.nonce()).matches()) {
            throw new InvalidRequestException("Invalid sigref nonce");
        }
        if (inv.refs() == null || inv.refs().isEmpty()) {
            throw new InvalidRequestException("Sigref refs must not be empty");
        }
        if (inv.timestamp() <= 0) {
            throw new InvalidRequestException("Invalid sigref timestamp");
        }
        if (previous != null && previous.isPresent()) {
            if (inv.timestamp() < previous.get().timestamp()) {
                throw new InvalidRequestException("Stale sigref timestamp (older than stored inventory)");
            }
        }
        if (inv.signature() == null || inv.signature().isBlank()) {
            throw new InvalidRequestException("Missing sigref signature");
        }

        byte[] sigBytes;
        try {
            sigBytes = Base64.getDecoder().decode(inv.signature());
        } catch (IllegalArgumentException e) {
            throw new InvalidRequestException("Invalid base64 sigref signature", e);
        }

        byte[] signingPayload = buildSigningPayload(inv);
        if (!Ed25519PeerIdUtil.verifyEd25519Signature(inv.peerId(), signingPayload, sigBytes)) {
            throw new InvalidRequestException("Invalid sigref Ed25519 signature");
        }
    }

    public byte[] serialize(SignedRefInventory inv) {
        try {
            return objectMapper.writeValueAsBytes(inv);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize sigref", e);
        }
    }

    public SignedRefInventory deserialize(byte[] jsonBytes) {
        if (jsonBytes == null || jsonBytes.length == 0) {
            throw new InvalidRequestException("Empty sigref payload");
        }
        try {
            return objectMapper.readValue(jsonBytes, SignedRefInventory.class);
        } catch (IOException e) {
            throw new InvalidRequestException("Malformed sigref JSON", e);
        }
    }

    public String computeRefsDigest(SignedRefInventory inv) {
        byte[] payload = buildSigningPayload(inv);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HEX.formatHex(digest.digest(payload));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public void storeInRepo(String rid, SignedRefInventory inv) {
        byte[] bytes = serialize(inv);
        gitStorageService.storeSigRefBlob(rid, inv.peerId(), bytes);
    }

    public Optional<SignedRefInventory> loadFromRepo(String rid, String peerId) {
        return gitStorageService.loadSigRefBlob(rid, peerId).map(this::deserialize);
    }

    private static TreeMap<String, String> validateAndSortRefs(Map<String, String> refs) {
        if (refs == null || refs.isEmpty()) {
            throw new InvalidRequestException("Reference map must not be empty");
        }
        TreeMap<String, String> sorted = new TreeMap<>();
        for (Map.Entry<String, String> entry : refs.entrySet()) {
            String ref = entry.getKey();
            String oid = entry.getValue();
            if (ref == null || ref.isBlank() || ref.contains("..")) {
                throw new InvalidRequestException("Invalid ref name in sigref: " + ref);
            }
            if (oid == null || !OID_PATTERN.matcher(oid).matches()) {
                throw new InvalidRequestException("Invalid commit OID in sigref for " + ref);
            }
            sorted.put(ref, oid);
        }
        return sorted;
    }
}
