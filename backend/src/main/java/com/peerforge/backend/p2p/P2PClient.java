package com.peerforge.backend.p2p;

import java.util.List;

public interface P2PClient {

    record NodeInfo(
            String peerId,
            List<String> listenAddrs,
            List<String> connectedPeers,
            byte[] publicKeyRaw
    ) {
    }

    record FetchedPack(
            byte[] packfile,
            byte[] sigrefJson
    ) {
    }

    NodeInfo getNodeInfo();

    byte[] signPayload(byte[] payload);

    void publishRepositoryAnnouncement(String rid, String refsDigest);

    FetchedPack fetchGitPack(String targetPeerId, String rid, List<String> wantRefs, List<String> haveOids);
}
