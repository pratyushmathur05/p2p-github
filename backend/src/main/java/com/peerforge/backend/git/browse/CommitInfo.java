package com.peerforge.backend.git.browse;

import java.time.OffsetDateTime;
import java.util.List;

public record CommitInfo(
        String oid,
        String shortOid,
        String shortMessage,
        String fullMessage,
        String authorName,
        String authorEmail,
        OffsetDateTime commitTime,
        List<String> parentOids
) {
}
