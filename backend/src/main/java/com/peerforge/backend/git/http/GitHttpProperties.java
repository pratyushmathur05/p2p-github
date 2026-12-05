package com.peerforge.backend.git.http;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "peerforge.git")
public class GitHttpProperties {

    private boolean autoAnnounceOnPush = true;
    private String defaultLocalPeerId = "";

    public boolean isAutoAnnounceOnPush() {
        return autoAnnounceOnPush;
    }

    public void setAutoAnnounceOnPush(boolean autoAnnounceOnPush) {
        this.autoAnnounceOnPush = autoAnnounceOnPush;
    }

    public String getDefaultLocalPeerId() {
        return defaultLocalPeerId;
    }

    public void setDefaultLocalPeerId(String defaultLocalPeerId) {
        this.defaultLocalPeerId = defaultLocalPeerId != null ? defaultLocalPeerId : "";
    }
}
