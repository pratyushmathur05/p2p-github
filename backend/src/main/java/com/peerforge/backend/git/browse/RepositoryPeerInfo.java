package com.peerforge.backend.git.browse;

import java.time.OffsetDateTime;

public record RepositoryPeerInfo(
        String peerId,
        String refsDigest,
        Long lastSigrefTimestamp,
        OffsetDateTime lastSyncedAt,
        boolean hasLocalNamespace
) {
}
