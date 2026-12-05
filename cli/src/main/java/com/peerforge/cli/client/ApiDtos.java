package com.peerforge.cli.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.OffsetDateTime;
import java.util.List;

public final class ApiDtos {

    private ApiDtos() {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record P2PStatusDto(
            String peerId,
            List<String> listenAddrs,
            List<String> connectedPeers
    ) {
    }

    public record CreateRepositoryDto(
            String name,
            String description,
            String creatorPeerId,
            String nonce
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RepositoryDto(
            String rid,
            String name,
            String description,
            String creatorPeerId,
            String identityDocumentJson,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record GitRefDto(
            String peerId,
            String refName,
            String objectId
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AnnounceResultDto(
            String rid,
            String peerId,
            String refsDigest,
            int refCount
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SyncResultDto(
            String rid,
            List<String> syncedPeers,
            int refsUpdated
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ApiErrorDto(
            int status,
            String error,
            String message
    ) {
    }

    public record AuthCredentialsDto(
            String username,
            String password
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record UserProfileDto(
            String username,
            String role,
            OffsetDateTime createdAt
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AuthTokenDto(
            String token,
            String tokenType,
            String username,
            long expiresIn
    ) {
    }
}
