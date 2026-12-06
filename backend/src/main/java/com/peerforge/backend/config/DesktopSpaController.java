package com.peerforge.backend.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

import java.nio.file.Files;
import java.nio.file.Path;

@Controller
@ConditionalOnProperty(name = "peerforge.desktop.ui-enabled", havingValue = "true")
public class DesktopSpaController {

    private final DesktopProperties desktopProperties;

    public DesktopSpaController(DesktopProperties desktopProperties) {
        this.desktopProperties = desktopProperties;
    }

    @GetMapping({
            "/",
            "/index.html",
            "/login",
            "/register",
            "/p2p",
            "/repos",
            "/repos/**"
    })
    public ResponseEntity<Resource> index() {
        Path indexPath = desktopProperties.resolveUiDirPath().resolve("index.html");
        if (!Files.isRegularFile(indexPath)) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_HTML)
                .body(new FileSystemResource(indexPath));
    }
}
