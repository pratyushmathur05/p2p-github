package com.peerforge.backend.git.browse;

public record BlobContentInfo(
        String path,
        String oid,
        long size,
        boolean binary,
        boolean truncated,
        String content
) {
}
