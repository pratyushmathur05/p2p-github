package com.peerforge.backend.config;

import com.peerforge.backend.pulls.PullRequestDtos;
import com.peerforge.backend.repositories.CreateRepositoryRequest;
import com.peerforge.backend.repositories.RepositoryResponse;
import com.peerforge.backend.security.AuthDtos;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("desktop")
class DesktopProfileIntegrationTest {

    private static final String PEER_A = "12D3KooWG6eQWbVMG28MyvuZtCHDRGVPwrQytNQAJDTt1SigYKNd";

    @TempDir
    static Path tempRoot;

    static Path dataDir;
    static Path uiDir;
    static Path reposDir;

    @LocalServerPort
    int port;

    @Autowired
    TestRestTemplate restTemplate;

    @BeforeAll
    static void initMockUiFiles() throws Exception {
        dataDir = Files.createDirectories(tempRoot.resolve("data"));
        uiDir = Files.createDirectories(tempRoot.resolve("ui"));
        reposDir = Files.createDirectories(tempRoot.resolve("repos"));
        Files.createDirectories(uiDir.resolve("assets"));

        Files.writeString(
                uiDir.resolve("index.html"),
                "<!doctype html><html><body><div id=\"root\">PeerForge SPA</div></body></html>",
                StandardCharsets.UTF_8
        );
        Files.writeString(
                uiDir.resolve("assets").resolve("app.js"),
                "console.log('peerforge-desktop');",
                StandardCharsets.UTF_8
        );
        Files.write(
                uiDir.resolve("peerforge-guide.pdf"),
                "%PDF-1.4\n%Mock PeerForge Guide\n".getBytes(StandardCharsets.US_ASCII)
        );
    }

    @DynamicPropertySource
    static void registerDesktopProps(DynamicPropertyRegistry registry) {
        registry.add("peerforge.desktop.data-dir", () -> tempRoot.resolve("data").toString());
        registry.add("peerforge.desktop.ui-dir", () -> tempRoot.resolve("ui").toString());
        registry.add("peerforge.storage.repositories-dir", () -> tempRoot.resolve("repos").toString());
        registry.add("peerforge.p2p.enabled", () -> "false");
    }

    @Test
    void desktopProfileServesStaticUiSpaFallbackAndFullApiOnFileH2(@TempDir Path workDir) throws Exception {
        String baseUrl = "http://localhost:" + port;

        // 1. Static UI & SPA routes return 200 OK without auth
        ResponseEntity<String> rootResp = restTemplate.getForEntity(baseUrl + "/", String.class);
        assertThat(rootResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rootResp.getBody()).contains("PeerForge SPA");

        ResponseEntity<String> loginSpa = restTemplate.getForEntity(baseUrl + "/login", String.class);
        assertThat(loginSpa.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(loginSpa.getBody()).contains("PeerForge SPA");

        ResponseEntity<String> repoSpa = restTemplate.getForEntity(baseUrl + "/repos/abc", String.class);
        assertThat(repoSpa.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(repoSpa.getBody()).contains("PeerForge SPA");

        ResponseEntity<String> assetResp = restTemplate.getForEntity(baseUrl + "/assets/app.js", String.class);
        assertThat(assetResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(assetResp.getBody()).contains("peerforge-desktop");

        ResponseEntity<byte[]> pdfResp = restTemplate.getForEntity(baseUrl + "/peerforge-guide.pdf", byte[].class);
        assertThat(pdfResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(new String(pdfResp.getBody(), StandardCharsets.US_ASCII)).startsWith("%PDF-1.4");

        // 2. Security boundary: /api/v1/repositories without JWT -> 401
        ResponseEntity<String> unauthApi = restTemplate.getForEntity(baseUrl + "/api/v1/repositories", String.class);
        assertThat(unauthApi.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // 3. Register + Login
        ResponseEntity<AuthDtos.UserProfileResponse> reg = restTemplate.postForEntity(
                baseUrl + "/api/v1/auth/register",
                new AuthDtos.RegisterRequest("desktop_user", "desktopPass1"),
                AuthDtos.UserProfileResponse.class
        );
        assertThat(reg.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        ResponseEntity<AuthDtos.AuthTokenResponse> login = restTemplate.postForEntity(
                baseUrl + "/api/v1/auth/login",
                new AuthDtos.LoginRequest("desktop_user", "desktopPass1"),
                AuthDtos.AuthTokenResponse.class
        );
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        String token = login.getBody().token();

        HttpHeaders authHeaders = new HttpHeaders();
        authHeaders.setBearerAuth(token);
        authHeaders.setContentType(MediaType.APPLICATION_JSON);

        // 4. Unknown /api/v1/nonexistent does NOT fall back to index.html
        ResponseEntity<String> nonexistentApi = restTemplate.exchange(
                baseUrl + "/api/v1/nonexistent",
                HttpMethod.GET,
                new HttpEntity<>(authHeaders),
                String.class
        );
        assertThat(nonexistentApi.getStatusCode().isError()).isTrue();
        assertThat(nonexistentApi.getBody()).doesNotContain("PeerForge SPA");

        // 5. Create repo, push commits, and create PR on file-backed H2
        ResponseEntity<RepositoryResponse> repoResp = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories",
                new HttpEntity<>(new CreateRepositoryRequest("desktop-repo", "Zero install", PEER_A, null), authHeaders),
                RepositoryResponse.class
        );
        assertThat(repoResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String rid = repoResp.getBody().rid();

        Path cloneDir = workDir.resolve("repo");
        try (Git git = Git.init().setDirectory(cloneDir.toFile()).setInitialBranch("main").call()) {
            Files.writeString(cloneDir.resolve("README.md"), "desktop\n", StandardCharsets.UTF_8);
            git.add().addFilepattern("README.md").call();
            git.commit().setAuthor("Desktop", "desktop@peerforge.local").setMessage("init").call();

            git.checkout().setCreateBranch(true).setName("feat").call();
            Files.writeString(cloneDir.resolve("feat.txt"), "feat\n", StandardCharsets.UTF_8);
            git.add().addFilepattern("feat.txt").call();
            git.commit().setAuthor("Desktop", "desktop@peerforge.local").setMessage("feat").call();

            git.push()
                    .setRemote(baseUrl + "/git/" + rid + ".git")
                    .setCredentialsProvider(new UsernamePasswordCredentialsProvider("desktop_user", "desktopPass1"))
                    .setRefSpecs(
                            new RefSpec("refs/heads/main:refs/heads/main"),
                            new RefSpec("refs/heads/feat:refs/heads/feat")
                    )
                    .call();
        }

        ResponseEntity<PullRequestDtos.PullRequestResponse> prResp = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/pulls",
                new HttpEntity<>(new PullRequestDtos.CreatePullRequestRequest(
                        "Desktop PR", null, "feat", null, "main"), authHeaders),
                PullRequestDtos.PullRequestResponse.class
        );
        assertThat(prResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(prResp.getBody().prNumber()).isEqualTo(1);
        assertThat(Files.exists(dataDir.resolve("peerforge.mv.db"))).isTrue();
    }
}
