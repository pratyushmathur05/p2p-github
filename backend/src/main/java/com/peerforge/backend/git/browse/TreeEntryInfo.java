package com.peerforge.backend.git.browse;

public record TreeEntryInfo(
        String name,
        String path,
        String type,
        String oid,
        long size
) {
}
