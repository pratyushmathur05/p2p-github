package com.peerforge.backend.p2p;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/p2p")
public class P2PStatusController {

    public record P2PStatusResponse(
            String peerId,
            List<String> listenAddrs,
            List<String> connectedPeers
    ) {
    }

    private final P2PClient p2pClient;

    public P2PStatusController(P2PClient p2pClient) {
        this.p2pClient = p2pClient;
    }

    @GetMapping("/status")
    public P2PStatusResponse status() {
        P2PClient.NodeInfo info = p2pClient.getNodeInfo();
        return new P2PStatusResponse(info.peerId(), info.listenAddrs(), info.connectedPeers());
    }
}
