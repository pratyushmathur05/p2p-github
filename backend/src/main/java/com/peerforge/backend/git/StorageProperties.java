package com.peerforge.backend.git;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;

@ConfigurationProperties(prefix = "peerforge.storage")
public class StorageProperties {

    private Path repositoriesDir = Path.of(System.getProperty("user.home"), ".peerforge", "repositories");

    public Path getRepositoriesDir() {
        return repositoriesDir;
    }

    public void setRepositoriesDir(Path repositoriesDir) {
        if (repositoriesDir != null) {
            this.repositoriesDir = repositoriesDir;
        }
    }
}
