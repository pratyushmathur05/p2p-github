package com.peerforge.backend.p2p;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public interface P2PClient {

    record NodeInfo(
            String peerId,
            List<String> listenAddrs,
            List<String> connectedPeers,
            byte[] publicKeyRaw
    ) {
    }

    record FetchedPackFile(
            Path packfile,
            byte[] sigrefJson
    ) implements AutoCloseable {
        @Override
        public void close() {
            if (packfile != null) {
                try {
                    Files.deleteIfExists(packfile);
                } catch (IOException ignored) {
                    // Best-effort cleanup for temporary packfile.
                }
            }
        }
    }

    NodeInfo getNodeInfo();

    byte[] signPayload(byte[] payload);

    void publishRepositoryAnnouncement(String rid, String refsDigest);

    FetchedPackFile fetchGitPackStream(String targetPeerId, String rid, List<String> wantRefs, List<String> haveOids);
}
