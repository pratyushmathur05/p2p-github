package com.peerforge.backend.git;

public record GitRefInfo(
        String peerId,
        String refName,
        String objectId
) {
}
