package com.peerforge.backend.repositories.identity;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.peerforge.backend.common.InvalidRequestException;
import org.erdtman.jcs.JsonCanonicalizer;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.regex.Pattern;

@Service
public class RepositoryIdService {

    private static final byte[] RID_DOMAIN_PREFIX =
            "peerforge:repo-id:v1\0".getBytes(StandardCharsets.UTF_8);

    private static final Pattern RID_PATTERN = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern PEER_ID_PATTERN = Pattern.compile("^[1-9A-HJ-NP-Za-km-z]{32,128}$");
    private static final Pattern REPO_NAME_PATTERN = Pattern.compile("^[a-zA-Z0-9._-]{1,100}$");
    private static final Pattern NONCE_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{8,128}$");

    private static final int DEFAULT_NONCE_BYTES = 16;
    private static final HexFormat HEX = HexFormat.of();

    private final ObjectMapper objectMapper;
    private final SecureRandom secureRandom = new SecureRandom();

    public RepositoryIdService(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public String generateNonce() {
        byte[] bytes = new byte[DEFAULT_NONCE_BYTES];
        secureRandom.nextBytes(bytes);
        return HEX.formatHex(bytes);
    }

    public void validateRid(String rid) {
        if (rid == null || !RID_PATTERN.matcher(rid).matches()) {
            throw new InvalidRequestException("Invalid RID format: expected 64 lowercase hexadecimal characters");
        }
    }

    public void validatePeerId(String peerId) {
        if (peerId == null || !PEER_ID_PATTERN.matcher(peerId).matches()) {
            throw new InvalidRequestException("Invalid Peer ID format");
        }
    }

    public void validateDocument(RepositoryIdentityDocument doc) {
        if (doc == null) {
            throw new InvalidRequestException("Repository identity document must not be null");
        }
        if (doc.version() != RepositoryIdentityDocument.CURRENT_VERSION) {
            throw new InvalidRequestException("Unsupported identity document version: " + doc.version());
        }
        validatePeerId(doc.creatorPeerId());
        if (doc.name() == null || !REPO_NAME_PATTERN.matcher(doc.name()).matches()
                || ".".equals(doc.name()) || "..".equals(doc.name())) {
            throw new InvalidRequestException("Invalid repository name");
        }
        if (doc.nonce() == null || !NONCE_PATTERN.matcher(doc.nonce()).matches()) {
            throw new InvalidRequestException("Invalid repository identity nonce");
        }
    }

    public byte[] canonicalize(RepositoryIdentityDocument doc) {
        validateDocument(doc);
        try {
            String rawJson = objectMapper.writeValueAsString(doc);
            JsonCanonicalizer canonicalizer = new JsonCanonicalizer(rawJson);
            return canonicalizer.getEncodedUTF8();
        } catch (JsonProcessingException e) {
            throw new InvalidRequestException("Failed to serialize repository identity document", e);
        } catch (IOException e) {
            throw new InvalidRequestException("Failed to canonicalize repository identity document", e);
        }
    }

    public String canonicalizeAsString(RepositoryIdentityDocument doc) {
        return new String(canonicalize(doc), StandardCharsets.UTF_8);
    }

    public String deriveRid(RepositoryIdentityDocument doc) {
        byte[] canonicalBytes = canonicalize(doc);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(RID_DOMAIN_PREFIX);
            digest.update(canonicalBytes);
            return HEX.formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }
}
