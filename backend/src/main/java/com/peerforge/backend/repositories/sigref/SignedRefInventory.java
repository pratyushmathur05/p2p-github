package com.peerforge.backend.repositories.sigref;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Map;

public record SignedRefInventory(
        @JsonProperty("version") int version,
        @JsonProperty("rid") String rid,
        @JsonProperty("peerId") String peerId,
        @JsonProperty("timestamp") long timestamp,
        @JsonProperty("nonce") String nonce,
        @JsonProperty("refs") Map<String, String> refs,
        @JsonProperty("signature") String signature
) {
    public static final int CURRENT_VERSION = 1;
}
