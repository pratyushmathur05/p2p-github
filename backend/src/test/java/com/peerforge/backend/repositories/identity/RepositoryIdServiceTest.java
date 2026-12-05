package com.peerforge.backend.repositories.identity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.peerforge.backend.common.InvalidRequestException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RepositoryIdServiceTest {

    private static final String VALID_PEER_ID = "12D3KooWG6eQWbVMG28MyvuZtCHDRGVPwrQytNQAJDTt1SigYKNd";
    private final RepositoryIdService service = new RepositoryIdService(new ObjectMapper());

    @Test
    void deriveRidIsDeterministicAndFollowsRfc8785Canonicalization() {
        RepositoryIdentityDocument doc1 = new RepositoryIdentityDocument(
                1, VALID_PEER_ID, "peerforge-core", "0123456789abcdef0123456789abcdef");
        RepositoryIdentityDocument doc2 = new RepositoryIdentityDocument(
                1, VALID_PEER_ID, "peerforge-core", "0123456789abcdef0123456789abcdef");

        String canonical = service.canonicalizeAsString(doc1);
        // RFC 8785 sorts object keys lexicographically without whitespace: creatorPeerId, name, nonce, version
        assertThat(canonical).isEqualTo(
                "{\"creatorPeerId\":\"" + VALID_PEER_ID + "\",\"name\":\"peerforge-core\",\"nonce\":\"0123456789abcdef0123456789abcdef\",\"version\":1}");

        String rid1 = service.deriveRid(doc1);
        String rid2 = service.deriveRid(doc2);
        assertThat(rid1).matches("^[0-9a-f]{64}$");
        assertThat(rid1).isEqualTo(rid2);

        // Distinct nonces produce distinct RIDs for the same creator and name.
        RepositoryIdentityDocument doc3 = new RepositoryIdentityDocument(
                1, VALID_PEER_ID, "peerforge-core", "fedcba9876543210fedcba9876543210");
        assertThat(service.deriveRid(doc3)).isNotEqualTo(rid1);
    }

    @Test
    void rejectsInvalidRids() {
        assertThatThrownBy(() -> service.validateRid(null)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.validateRid("abc")).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.validateRid("../etc/passwd")).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.validateRid("A".repeat(64))).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.validateRid("g".repeat(64))).isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void rejectsInvalidIdentityDocuments() {
        assertThatThrownBy(() -> service.deriveRid(null))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.deriveRid(new RepositoryIdentityDocument(2, VALID_PEER_ID, "repo", "0123456789abcdef")))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.deriveRid(new RepositoryIdentityDocument(1, "bad-peer", "repo", "0123456789abcdef")))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.deriveRid(new RepositoryIdentityDocument(1, VALID_PEER_ID, "../evil", "0123456789abcdef")))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.deriveRid(new RepositoryIdentityDocument(1, VALID_PEER_ID, "repo", "short")))
                .isInstanceOf(InvalidRequestException.class);
    }
}
