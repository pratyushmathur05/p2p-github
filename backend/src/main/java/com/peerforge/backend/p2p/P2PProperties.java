package com.peerforge.backend.p2p;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "peerforge.p2p")
public class P2PProperties {

    private boolean enabled = false;
    private String nodeGrpcAddr = "127.0.0.1:9090";
    private String gitBackendAddr = "127.0.0.1:9091";
    private int maxPackMessageBytes = 16 * 1024 * 1024;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getNodeGrpcAddr() {
        return nodeGrpcAddr;
    }

    public void setNodeGrpcAddr(String nodeGrpcAddr) {
        this.nodeGrpcAddr = nodeGrpcAddr;
    }

    public String getGitBackendAddr() {
        return gitBackendAddr;
    }

    public void setGitBackendAddr(String gitBackendAddr) {
        this.gitBackendAddr = gitBackendAddr;
    }

    public int getMaxPackMessageBytes() {
        return maxPackMessageBytes;
    }

    public void setMaxPackMessageBytes(int maxPackMessageBytes) {
        this.maxPackMessageBytes = maxPackMessageBytes;
    }
}
