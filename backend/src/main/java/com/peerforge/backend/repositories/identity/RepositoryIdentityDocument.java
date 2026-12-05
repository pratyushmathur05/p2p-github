package com.peerforge.backend.repositories.identity;

import com.fasterxml.jackson.annotation.JsonProperty;

public record RepositoryIdentityDocument(
        @JsonProperty("version") int version,
        @JsonProperty("creatorPeerId") String creatorPeerId,
        @JsonProperty("name") String name,
        @JsonProperty("nonce") String nonce
) {
    public static final int CURRENT_VERSION = 1;
}
