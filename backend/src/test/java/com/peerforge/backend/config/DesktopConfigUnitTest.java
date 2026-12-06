package com.peerforge.backend.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.assertj.core.api.Assertions.assertThat;

class DesktopConfigUnitTest {

    @Test
    void desktopPropertiesGettersSettersAndDefaultResolution(@TempDir Path tempDir) {
        DesktopProperties props = new DesktopProperties();
        assertThat(props.isUiEnabled()).isFalse();
        assertThat(props.getUiDir()).isEqualTo("../frontend/dist");
        assertThat(props.getDataDir()).isEmpty();
        assertThat(props.resolveUiDirPath()).isEqualTo(Paths.get("../frontend/dist").toAbsolutePath().normalize());

        props.setUiEnabled(true);
        props.setDataDir(tempDir.toString());
        props.setUiDir("  ");
        assertThat(props.isUiEnabled()).isTrue();
        assertThat(props.getDataDir()).isEqualTo(tempDir.toString());
        assertThat(props.resolveUiDirPath()).isEqualTo(Paths.get("../frontend/dist").toAbsolutePath().normalize());

        props.setUiDir(null);
        assertThat(props.resolveUiDirPath()).isEqualTo(Paths.get("../frontend/dist").toAbsolutePath().normalize());

        props.setUiDir("  " + tempDir + "  ");
        assertThat(props.resolveUiDirPath()).isEqualTo(tempDir.toAbsolutePath().normalize());
    }

    @Test
    void toDirectoryUriAlwaysEndsWithSlash(@TempDir Path tempDir) {
        String uri = DesktopUiWebConfig.toDirectoryUri(tempDir);
        assertThat(uri).endsWith("/");

        Path filePath = tempDir.resolve("file.txt");
        assertThat(DesktopUiWebConfig.toDirectoryUri(filePath)).endsWith("/");
    }

    @Test
    void spaControllerServesIndexWhenPresentAnd404WhenMissing(@TempDir Path tempDir) throws Exception {
        DesktopProperties props = new DesktopProperties();
        props.setUiDir(tempDir.toString());
        DesktopSpaController controller = new DesktopSpaController(props);

        ResponseEntity<Resource> missing = controller.index();
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        Path index = tempDir.resolve("index.html");
        Files.writeString(index, "<html><body>PeerForge Desktop</body></html>", StandardCharsets.UTF_8);

        ResponseEntity<Resource> found = controller.index();
        assertThat(found.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(found.getHeaders().getContentType()).isEqualTo(MediaType.TEXT_HTML);
        assertThat(found.getBody()).isNotNull();
        assertThat(found.getBody().getContentAsString(StandardCharsets.UTF_8))
                .contains("PeerForge Desktop");
    }
}
