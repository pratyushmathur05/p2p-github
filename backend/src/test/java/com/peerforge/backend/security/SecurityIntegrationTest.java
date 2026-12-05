package com.peerforge.backend.security;

import com.peerforge.backend.p2p.P2PAnnouncementListener;
import com.peerforge.backend.p2p.P2PClient;
import com.peerforge.backend.repositories.CreateRepositoryRequest;
import com.peerforge.backend.repositories.RepositoryResponse;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.TransportException;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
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
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SecurityIntegrationTest {

    private static final String PEER_A = "12D3KooWG6eQWbVMG28MyvuZtCHDRGVPwrQytNQAJDTt1SigYKNd";

    @TempDir
    static Path tempReposDir;

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:peerforge_security;MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        registry.add("spring.datasource.driverClassName", () -> "org.h2.Driver");
        registry.add("spring.datasource.username", () -> "sa");
        registry.add("spring.datasource.password", () -> "");
        registry.add("peerforge.storage.repositories-dir", () -> tempReposDir.toString());
        registry.add("peerforge.p2p.enabled", () -> "false");
    }

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    @MockitoBean
    private P2PClient p2pClient;

    @MockitoBean
    private P2PAnnouncementListener announcementListener;

    @Test
    void registerLoginMeAndUnauthenticatedApiRejectionWork() {
        String baseUrl = "http://localhost:" + port;

        // Unauthenticated /api/v1/repositories -> 401
        ResponseEntity<String> unauthRepos = restTemplate.getForEntity(baseUrl + "/api/v1/repositories", String.class);
        assertThat(unauthRepos.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // Unauthenticated /api/v1/auth/me -> 401
        ResponseEntity<String> unauthMe = restTemplate.getForEntity(baseUrl + "/api/v1/auth/me", String.class);
        assertThat(unauthMe.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // Register -> 201
        ResponseEntity<AuthDtos.UserProfileResponse> reg = restTemplate.postForEntity(
                baseUrl + "/api/v1/auth/register",
                new AuthDtos.RegisterRequest("sec_alice", "password123"),
                AuthDtos.UserProfileResponse.class
        );
        assertThat(reg.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(reg.getBody().username()).isEqualTo("sec_alice");
        assertThat(reg.getBody().role()).isEqualTo("USER");

        // Duplicate register -> 409
        ResponseEntity<String> dup = restTemplate.postForEntity(
                baseUrl + "/api/v1/auth/register",
                new AuthDtos.RegisterRequest("sec_alice", "password123"),
                String.class
        );
        assertThat(dup.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        // Invalid login -> 401
        ResponseEntity<String> badLogin = restTemplate.postForEntity(
                baseUrl + "/api/v1/auth/login",
                new AuthDtos.LoginRequest("sec_alice", "wrongpass"),
                String.class
        );
        assertThat(badLogin.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // Valid login -> 200 + JWT
        ResponseEntity<AuthDtos.AuthTokenResponse> login = restTemplate.postForEntity(
                baseUrl + "/api/v1/auth/login",
                new AuthDtos.LoginRequest("sec_alice", "password123"),
                AuthDtos.AuthTokenResponse.class
        );
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(login.getBody().tokenType()).isEqualTo("Bearer");
        assertThat(login.getBody().token()).isNotBlank();

        // Authenticated /api/v1/auth/me -> 200
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(login.getBody().token());
        ResponseEntity<AuthDtos.UserProfileResponse> me = restTemplate.exchange(
                baseUrl + "/api/v1/auth/me",
                HttpMethod.GET,
                new HttpEntity<>(headers),
                AuthDtos.UserProfileResponse.class
        );
        assertThat(me.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(me.getBody().username()).isEqualTo("sec_alice");
    }

    @Test
    void ownershipEnforcementAndSmartHttpPasswordAndJwtPushWork(@TempDir Path workDir) throws Exception {
        when(p2pClient.getNodeInfo()).thenReturn(new P2PClient.NodeInfo(PEER_A, List.of(), List.of(), new byte[32]));
        String baseUrl = "http://localhost:" + port;

        // Register & login owner (alice) and non-owner (bob)
        String aliceToken = registerAndLogin(baseUrl, "owner_alice", "alicePass1");
        String bobToken = registerAndLogin(baseUrl, "other_bob", "bobPass1");

        HttpHeaders aliceHeaders = new HttpHeaders();
        aliceHeaders.setBearerAuth(aliceToken);

        ResponseEntity<RepositoryResponse> created = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories",
                new HttpEntity<>(new CreateRepositoryRequest("owned-repo", "Owned", PEER_A, null), aliceHeaders),
                RepositoryResponse.class
        );
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody().ownerUsername()).isEqualTo("owner_alice");
        String rid = created.getBody().rid();

        // Non-owner bob cannot announce or sync -> 403
        HttpHeaders bobHeaders = new HttpHeaders();
        bobHeaders.setBearerAuth(bobToken);

        ResponseEntity<String> bobAnnounce = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/announce",
                new HttpEntity<>(bobHeaders),
                String.class
        );
        assertThat(bobAnnounce.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<String> bobSync = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/sync",
                new HttpEntity<>(bobHeaders),
                String.class
        );
        assertThat(bobSync.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // Prepare local Git repo
        Path localDir = workDir.resolve("work");
        String remoteUrl = baseUrl + "/git/" + rid + ".git";
        try (Git git = Git.init().setDirectory(localDir.toFile()).setInitialBranch("main").call()) {
            Files.writeString(localDir.resolve("file.txt"), "v1\n", StandardCharsets.UTF_8);
            git.add().addFilepattern("file.txt").call();
            git.commit().setAuthor("Alice", "alice@peerforge.local").setMessage("init").call();

            // Unauthenticated git push -> fails
            assertThatThrownBy(() -> git.push()
                    .setRemote(remoteUrl)
                    .setRefSpecs(new RefSpec("refs/heads/main:refs/heads/main"))
                    .call())
                    .isInstanceOf(TransportException.class);

            // Non-owner bob git push -> fails (403)
            assertThatThrownBy(() -> git.push()
                    .setRemote(remoteUrl)
                    .setCredentialsProvider(new UsernamePasswordCredentialsProvider("other_bob", "bobPass1"))
                    .setRefSpecs(new RefSpec("refs/heads/main:refs/heads/main"))
                    .call())
                    .isInstanceOf(TransportException.class);

            // Owner alice push with password -> succeeds
            git.push()
                    .setRemote(remoteUrl)
                    .setCredentialsProvider(new UsernamePasswordCredentialsProvider("owner_alice", "alicePass1"))
                    .setRefSpecs(new RefSpec("refs/heads/main:refs/heads/main"))
                    .call();

            // Second commit pushed by owner alice using JWT as Basic Auth password -> succeeds
            Files.writeString(localDir.resolve("file.txt"), "v2\n", StandardCharsets.UTF_8);
            git.add().addFilepattern("file.txt").call();
            git.commit().setAuthor("Alice", "alice@peerforge.local").setMessage("second").call();

            git.push()
                    .setRemote(remoteUrl)
                    .setCredentialsProvider(new UsernamePasswordCredentialsProvider("owner_alice", aliceToken))
                    .setRefSpecs(new RefSpec("refs/heads/main:refs/heads/main"))
                    .call();
        }
    }

    private String registerAndLogin(String baseUrl, String username, String password) {
        ResponseEntity<AuthDtos.UserProfileResponse> reg = restTemplate.postForEntity(
                baseUrl + "/api/v1/auth/register",
                new AuthDtos.RegisterRequest(username, password),
                AuthDtos.UserProfileResponse.class
        );
        assertThat(reg.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        ResponseEntity<AuthDtos.AuthTokenResponse> login = restTemplate.postForEntity(
                baseUrl + "/api/v1/auth/login",
                new AuthDtos.LoginRequest(username, password),
                AuthDtos.AuthTokenResponse.class
        );
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        return login.getBody().token();
    }
}
