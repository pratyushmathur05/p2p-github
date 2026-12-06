package com.peerforge.backend.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.nio.file.Paths;

@ConfigurationProperties(prefix = "peerforge.desktop")
public class DesktopProperties {

    private boolean uiEnabled = false;
    private String uiDir = "../frontend/dist";
    private String dataDir = "";

    public boolean isUiEnabled() {
        return uiEnabled;
    }

    public void setUiEnabled(boolean uiEnabled) {
        this.uiEnabled = uiEnabled;
    }

    public String getUiDir() {
        return uiDir;
    }

    public void setUiDir(String uiDir) {
        this.uiDir = uiDir;
    }

    public String getDataDir() {
        return dataDir;
    }

    public void setDataDir(String dataDir) {
        this.dataDir = dataDir;
    }

    public Path resolveUiDirPath() {
        String configured = (uiDir == null || uiDir.isBlank()) ? "../frontend/dist" : uiDir.trim();
        return Paths.get(configured).toAbsolutePath().normalize();
    }
}
