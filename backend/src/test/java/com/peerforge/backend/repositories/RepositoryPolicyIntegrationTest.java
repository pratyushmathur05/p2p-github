package com.peerforge.backend.repositories;

import com.peerforge.backend.p2p.P2PAnnouncementListener;
import com.peerforge.backend.p2p.P2PClient;
import com.peerforge.backend.security.AuthDtos;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.TransportException;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.transport.PushResult;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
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
class RepositoryPolicyIntegrationTest {

    private static final String PEER_A = "12D3KooWG6eQWbVMG28MyvuZtCHDRGVPwrQytNQAJDTt1SigYKNd";

    @TempDir
    static Path tempReposDir;

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:peerforge_policy;MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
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
    void forcePushProtectionAndCollaboratorDelegationWorkEndToEnd(@TempDir Path workDir) throws Exception {
        // Use JDK HttpClient so PATCH requests work with TestRestTemplate.
        restTemplate.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
        when(p2pClient.getNodeInfo()).thenReturn(new P2PClient.NodeInfo(PEER_A, List.of(), List.of(), new byte[32]));

        String baseUrl = "http://localhost:" + port;
        String ownerToken = registerAndLogin(baseUrl, "pol_owner", "ownerPass1");
        String collabToken = registerAndLogin(baseUrl, "pol_collab", "collabPass1");
        String outsiderToken = registerAndLogin(baseUrl, "pol_outsider", "outsiderPass1");

        HttpHeaders ownerHeaders = bearerHeaders(ownerToken);
        HttpHeaders collabHeaders = bearerHeaders(collabToken);
        HttpHeaders outsiderHeaders = bearerHeaders(outsiderToken);

        ResponseEntity<RepositoryResponse> created = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories",
                new HttpEntity<>(new CreateRepositoryRequest("policy-repo", "Policy", PEER_A, null), ownerHeaders),
                RepositoryResponse.class
        );
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody().allowForcePush()).isFalse();
        String rid = created.getBody().rid();

        // 1. Collaborator management validation & authorization
        ResponseEntity<String> nonOwnerAdd = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/collaborators",
                new HttpEntity<>(new RepositoryPolicyDtos.AddCollaboratorRequest("pol_outsider"), outsiderHeaders),
                String.class
        );
        assertThat(nonOwnerAdd.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<String> missingUserAdd = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/collaborators",
                new HttpEntity<>(new RepositoryPolicyDtos.AddCollaboratorRequest("no_such_user"), ownerHeaders),
                String.class
        );
        assertThat(missingUserAdd.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        ResponseEntity<String> selfOwnerAdd = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/collaborators",
                new HttpEntity<>(new RepositoryPolicyDtos.AddCollaboratorRequest("pol_owner"), ownerHeaders),
                String.class
        );
        assertThat(selfOwnerAdd.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<RepositoryPolicyDtos.CollaboratorResponse> addedCollab = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/collaborators",
                new HttpEntity<>(new RepositoryPolicyDtos.AddCollaboratorRequest("pol_collab"), ownerHeaders),
                RepositoryPolicyDtos.CollaboratorResponse.class
        );
        assertThat(addedCollab.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(addedCollab.getBody().username()).isEqualTo("pol_collab");
        assertThat(addedCollab.getBody().role()).isEqualTo("COLLABORATOR");

        ResponseEntity<String> duplicateAdd = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/collaborators",
                new HttpEntity<>(new RepositoryPolicyDtos.AddCollaboratorRequest("pol_collab"), ownerHeaders),
                String.class
        );
        assertThat(duplicateAdd.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        ResponseEntity<List<RepositoryPolicyDtos.CollaboratorResponse>> listed = restTemplate.exchange(
                baseUrl + "/api/v1/repositories/" + rid + "/collaborators",
                HttpMethod.GET,
                new HttpEntity<>(outsiderHeaders),
                new ParameterizedTypeReference<>() {}
        );
        assertThat(listed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listed.getBody()).hasSize(1);
        assertThat(listed.getBody().get(0).username()).isEqualTo("pol_collab");

        // 2. Owner pushes initial commit + second commit, then collaborator pushes fast-forward commit
        String remoteUrl = baseUrl + "/git/" + rid + ".git";
        Path ownerWork = workDir.resolve("owner-work");
        RevCommit c1;
        RevCommit c2;
        try (Git ownerGit = Git.init().setDirectory(ownerWork.toFile()).setInitialBranch("main").call()) {
            Files.writeString(ownerWork.resolve("README.md"), "v1\n", StandardCharsets.UTF_8);
            ownerGit.add().addFilepattern("README.md").call();
            c1 = ownerGit.commit().setAuthor("Owner", "owner@peerforge.local").setMessage("c1").call();

            Files.writeString(ownerWork.resolve("README.md"), "v2\n", StandardCharsets.UTF_8);
            ownerGit.add().addFilepattern("README.md").call();
            c2 = ownerGit.commit().setAuthor("Owner", "owner@peerforge.local").setMessage("c2").call();

            ownerGit.push()
                    .setRemote(remoteUrl)
                    .setCredentialsProvider(new UsernamePasswordCredentialsProvider("pol_owner", "ownerPass1"))
                    .setRefSpecs(new RefSpec("refs/heads/main:refs/heads/main"))
                    .call();
        }

        // Collaborator clones, commits c3, and pushes fast-forward
        Path collabWork = workDir.resolve("collab-work");
        try (Git collabGit = Git.cloneRepository().setURI(remoteUrl).setDirectory(collabWork.toFile()).setBranch("refs/heads/main").call()) {
            Files.writeString(collabWork.resolve("COLLAB.txt"), "by collab\n", StandardCharsets.UTF_8);
            collabGit.add().addFilepattern("COLLAB.txt").call();
            collabGit.commit().setAuthor("Collab", "collab@peerforge.local").setMessage("c3").call();

            Iterable<PushResult> ffResults = collabGit.push()
                    .setRemote(remoteUrl)
                    .setCredentialsProvider(new UsernamePasswordCredentialsProvider("pol_collab", "collabPass1"))
                    .setRefSpecs(new RefSpec("refs/heads/main:refs/heads/main"))
                    .call();
            RemoteRefUpdate update = ffResults.iterator().next().getRemoteUpdate("refs/heads/main");
            assertThat(update.getStatus()).isEqualTo(RemoteRefUpdate.Status.OK);
        }

        // Collaborator can announce (and sync is permitted past auth; fails with 400 only because no connected peers)
        ResponseEntity<String> collabAnnounce = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/announce",
                new HttpEntity<>(collabHeaders),
                String.class
        );
        // With p2p.enabled=false and standard refs/heads/main, announce either succeeds or returns 400 if no namespaced refs; must NOT be 403.
        assertThat(collabAnnounce.getStatusCode()).isNotEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<String> collabSync = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/sync",
                new HttpEntity<>(collabHeaders),
                String.class
        );
        assertThat(collabSync.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST); // passed 403 auth, hit "No connected peers"

        // 3. Force push is rejected by default (allowForcePush=false)
        Path forceWork = workDir.resolve("force-work");
        try (Git forceGit = Git.cloneRepository().setURI(remoteUrl).setDirectory(forceWork.toFile()).setBranch("refs/heads/main").call()) {
            // Reset to c1 and create divergent commit cAlt
            forceGit.reset().setMode(org.eclipse.jgit.api.ResetCommand.ResetType.HARD).setRef(c1.getName()).call();
            Files.writeString(forceWork.resolve("ALT.txt"), "divergent\n", StandardCharsets.UTF_8);
            forceGit.add().addFilepattern("ALT.txt").call();
            forceGit.commit().setAuthor("Owner", "owner@peerforge.local").setMessage("divergent").call();

            Iterable<PushResult> rejected = forceGit.push()
                    .setRemote(remoteUrl)
                    .setForce(true)
                    .setCredentialsProvider(new UsernamePasswordCredentialsProvider("pol_owner", "ownerPass1"))
                    .setRefSpecs(new RefSpec("+refs/heads/main:refs/heads/main"))
                    .call();
            RemoteRefUpdate rejectedUpdate = rejected.iterator().next().getRemoteUpdate("refs/heads/main");
            assertThat(rejectedUpdate.getStatus())
                    .isIn(RemoteRefUpdate.Status.REJECTED_NONFASTFORWARD, RemoteRefUpdate.Status.REJECTED_OTHER_REASON);
            assertThat(rejectedUpdate.getMessage()).containsIgnoringCase("non-fast");

            // Non-owner cannot enable allowForcePush -> 403
            ResponseEntity<String> nonOwnerPatch = restTemplate.exchange(
                    baseUrl + "/api/v1/repositories/" + rid + "/settings",
                    HttpMethod.PATCH,
                    new HttpEntity<>(new RepositoryPolicyDtos.RepositorySettingsRequest(true), collabHeaders),
                    String.class
            );
            assertThat(nonOwnerPatch.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

            // Owner enables allowForcePush=true -> force push succeeds
            ResponseEntity<RepositoryPolicyDtos.RepositorySettingsResponse> enabledPatch = restTemplate.exchange(
                    baseUrl + "/api/v1/repositories/" + rid + "/settings",
                    HttpMethod.PATCH,
                    new HttpEntity<>(new RepositoryPolicyDtos.RepositorySettingsRequest(true), ownerHeaders),
                    RepositoryPolicyDtos.RepositorySettingsResponse.class
            );
            assertThat(enabledPatch.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(enabledPatch.getBody().allowForcePush()).isTrue();

            Iterable<PushResult> accepted = forceGit.push()
                    .setRemote(remoteUrl)
                    .setForce(true)
                    .setCredentialsProvider(new UsernamePasswordCredentialsProvider("pol_owner", "ownerPass1"))
                    .setRefSpecs(new RefSpec("+refs/heads/main:refs/heads/main"))
                    .call();
            RemoteRefUpdate acceptedUpdate = accepted.iterator().next().getRemoteUpdate("refs/heads/main");
            assertThat(acceptedUpdate.getStatus()).isEqualTo(RemoteRefUpdate.Status.OK);
        }

        // 4. Remove collaborator -> 204, then removed collaborator gets 403 on announce/sync/push
        ResponseEntity<Void> removed = restTemplate.exchange(
                baseUrl + "/api/v1/repositories/" + rid + "/collaborators/pol_collab",
                HttpMethod.DELETE,
                new HttpEntity<>(ownerHeaders),
                Void.class
        );
        assertThat(removed.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        ResponseEntity<String> revokedSync = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/sync",
                new HttpEntity<>(collabHeaders),
                String.class
        );
        assertThat(revokedSync.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        try (Git collabGit = Git.open(collabWork.toFile())) {
            Files.writeString(collabWork.resolve("REVOKED.txt"), "blocked\n", StandardCharsets.UTF_8);
            collabGit.add().addFilepattern("REVOKED.txt").call();
            collabGit.commit().setAuthor("Collab", "collab@peerforge.local").setMessage("revoked").call();

            assertThatThrownBy(() -> collabGit.push()
                    .setRemote(remoteUrl)
                    .setCredentialsProvider(new UsernamePasswordCredentialsProvider("pol_collab", "collabPass1"))
                    .setRefSpecs(new RefSpec("refs/heads/main:refs/heads/main"))
                    .call())
                    .isInstanceOf(TransportException.class);
        }

        // Verify c2 was created and reachable in test scope.
        assertThat(ObjectId.isId(c2.getName())).isTrue();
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

    private static HttpHeaders bearerHeaders(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }
}
