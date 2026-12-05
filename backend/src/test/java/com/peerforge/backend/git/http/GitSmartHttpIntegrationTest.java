package com.peerforge.backend.git.http;

import com.peerforge.backend.git.GitRefInfo;
import com.peerforge.backend.git.GitStorageService;
import com.peerforge.backend.p2p.P2PAnnouncementListener;
import com.peerforge.backend.p2p.P2PClient;
import com.peerforge.backend.repositories.CreateRepositoryRequest;
import com.peerforge.backend.repositories.RepositoryResponse;
import com.peerforge.backend.repositories.sigref.SigRefService;
import com.peerforge.backend.repositories.sigref.SignedRefInventory;
import com.peerforge.backend.security.AuthDtos;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.revwalk.RevCommit;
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

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.EdECPublicKey;
import java.security.spec.NamedParameterSpec;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GitSmartHttpIntegrationTest {

    private static final String BASE58 = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz";

    @TempDir
    static Path tempReposDir;

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:peerforge_smart_http;MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        registry.add("spring.datasource.driverClassName", () -> "org.h2.Driver");
        registry.add("spring.datasource.username", () -> "sa");
        registry.add("spring.datasource.password", () -> "");
        registry.add("peerforge.storage.repositories-dir", () -> tempReposDir.toString());
        registry.add("peerforge.p2p.enabled", () -> "true");
        registry.add("peerforge.p2p.git-backend-addr", () -> "127.0.0.1:0");
        registry.add("peerforge.git.auto-announce-on-push", () -> "true");
    }

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private GitStorageService gitStorageService;

    @Autowired
    private SigRefService sigRefService;

    @MockitoBean
    private P2PClient p2pClient;

    @MockitoBean
    private P2PAnnouncementListener announcementListener;

    @Test
    void validatesRidMissingRepoAndUnsupportedService() {
        String baseUrl = "http://localhost:" + port;

        ResponseEntity<String> badRid = restTemplate.getForEntity(
                baseUrl + "/git/invalid-rid.git/info/refs?service=git-upload-pack", String.class);
        assertThat(badRid.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        String missingRid = "0".repeat(64);
        ResponseEntity<String> missingRepo = restTemplate.getForEntity(
                baseUrl + "/git/" + missingRid + ".git/info/refs?service=git-upload-pack", String.class);
        assertThat(missingRepo.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        ResponseEntity<String> missingUpload = restTemplate.postForEntity(
                baseUrl + "/git/" + missingRid + ".git/git-upload-pack", new HttpEntity<>(new byte[0]), String.class);
        assertThat(missingUpload.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        ResponseEntity<String> missingReceiveUnauth = restTemplate.postForEntity(
                baseUrl + "/git/" + missingRid + ".git/git-receive-pack", new HttpEntity<>(new byte[0]), String.class);
        assertThat(missingReceiveUnauth.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        restTemplate.postForEntity(
                baseUrl + "/api/v1/auth/register",
                new AuthDtos.RegisterRequest("gitprobe", "secret123"),
                AuthDtos.UserProfileResponse.class
        );
        HttpHeaders basicHeaders = new HttpHeaders();
        basicHeaders.setBasicAuth("gitprobe", "secret123");
        ResponseEntity<String> missingReceive = restTemplate.postForEntity(
                baseUrl + "/git/" + missingRid + ".git/git-receive-pack",
                new HttpEntity<>(new byte[0], basicHeaders),
                String.class
        );
        assertThat(missingReceive.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void supportsRealGitPushNamespaceMirrorSigRefAnnounceAndClone(@TempDir Path workDir) throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
        kpg.initialize(NamedParameterSpec.ED25519);
        KeyPair kp = kpg.generateKeyPair();
        String localPeerId = toPeerId((EdECPublicKey) kp.getPublic());

        when(p2pClient.getNodeInfo()).thenReturn(
                new P2PClient.NodeInfo(localPeerId, List.of(), List.of(), new byte[32]));
        when(p2pClient.signPayload(any())).thenAnswer(inv -> {
            byte[] payload = inv.getArgument(0);
            Signature s = Signature.getInstance("Ed25519");
            s.initSign(kp.getPrivate());
            s.update(payload);
            return s.sign();
        });

        String baseUrl = "http://localhost:" + port;
        restTemplate.postForEntity(
                baseUrl + "/api/v1/auth/register",
                new AuthDtos.RegisterRequest("smartuser", "secret123"),
                AuthDtos.UserProfileResponse.class
        );
        ResponseEntity<AuthDtos.AuthTokenResponse> loginResp = restTemplate.postForEntity(
                baseUrl + "/api/v1/auth/login",
                new AuthDtos.LoginRequest("smartuser", "secret123"),
                AuthDtos.AuthTokenResponse.class
        );
        assertThat(loginResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        String jwt = loginResp.getBody().token();

        HttpHeaders authHeaders = new HttpHeaders();
        authHeaders.setBearerAuth(jwt);
        ResponseEntity<RepositoryResponse> created = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories",
                new HttpEntity<>(new CreateRepositoryRequest("smart-http-repo", "Smart HTTP test", localPeerId, null), authHeaders),
                RepositoryResponse.class
        );
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String rid = created.getBody().rid();

        // Unsupported service on existing repo returns 403
        ResponseEntity<String> badService = restTemplate.exchange(
                baseUrl + "/git/" + rid + ".git/info/refs?service=git-evil",
                HttpMethod.GET,
                HttpEntity.EMPTY,
                String.class
        );
        assertThat(badService.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // Initialize a local working repository, commit a file, and push via Smart-HTTP.
        Path localRepoDir = workDir.resolve("local-work");
        String remoteUrl = baseUrl + "/git/" + rid + ".git";
        String commitHex;
        try (Git localGit = Git.init().setDirectory(localRepoDir.toFile()).setInitialBranch("main").call()) {
            Files.writeString(localRepoDir.resolve("hello.txt"), "hello smart http\n", StandardCharsets.UTF_8);
            localGit.add().addFilepattern("hello.txt").call();
            RevCommit commit = localGit.commit()
                    .setAuthor("Alice", "alice@peerforge.local")
                    .setMessage("feat: smart http push\n")
                    .call();
            commitHex = commit.getId().getName();

            localGit.push()
                    .setRemote(remoteUrl)
                    .setCredentialsProvider(new UsernamePasswordCredentialsProvider("smartuser", "secret123"))
                    .setRefSpecs(new RefSpec("refs/heads/main:refs/heads/main"))
                    .call();
        }

        // Verify peer-namespaced ref was mirrored and sigref + GossipSub announcement triggered.
        List<GitRefInfo> nsRefs = gitStorageService.listRefs(rid, localPeerId);
        assertThat(nsRefs).containsExactly(new GitRefInfo(localPeerId, "refs/heads/main", commitHex));

        Optional<SignedRefInventory> storedSigRef = sigRefService.loadFromRepo(rid, localPeerId);
        assertThat(storedSigRef).isPresent();
        assertThat(storedSigRef.get().refs()).containsEntry("refs/heads/main", commitHex);
        verify(p2pClient).publishRepositoryAnnouncement(eq(rid), anyString());

        // Clone via default URL and verify exact commit and file content.
        Path cloneDir = workDir.resolve("cloned-default");
        try (Git cloned = Git.cloneRepository()
                .setURI(remoteUrl)
                .setDirectory(cloneDir.toFile())
                .setBranch("refs/heads/main")
                .call()) {
            assertThat(Files.readString(cloneDir.resolve("hello.txt"), StandardCharsets.UTF_8))
                    .isEqualToNormalizingNewlines("hello smart http\n");
            RevCommit head = cloned.log().setMaxCount(1).call().iterator().next();
            assertThat(head.getId().getName()).isEqualTo(commitHex);
        }

        // Clone explicitly from peer-namespaced Smart-HTTP URL and verify content matches.
        Path cloneNsDir = workDir.resolve("cloned-ns");
        String peerRemoteUrl = baseUrl + "/git/peers/" + localPeerId + "/" + rid + ".git";
        try (Git clonedNs = Git.cloneRepository()
                .setURI(peerRemoteUrl)
                .setDirectory(cloneNsDir.toFile())
                .call()) {
            assertThat(Files.readString(cloneNsDir.resolve("hello.txt"), StandardCharsets.UTF_8))
                    .isEqualToNormalizingNewlines("hello smart http\n");
        }
    }

    private static String toPeerId(EdECPublicKey pub) {
        byte[] raw = new byte[32];
        byte[] yBytes = pub.getPoint().getY().toByteArray();
        for (int i = 0; i < Math.min(32, yBytes.length); i++) {
            raw[i] = yBytes[yBytes.length - 1 - i];
        }
        if (pub.getPoint().isXOdd()) {
            raw[31] |= (byte) 0x80;
        }
        byte[] multihash = new byte[38];
        multihash[0] = 0x00;
        multihash[1] = 0x24;
        multihash[2] = 0x08;
        multihash[3] = 0x01;
        multihash[4] = 0x12;
        multihash[5] = 0x20;
        System.arraycopy(raw, 0, multihash, 6, 32);
        int zeros = 0;
        while (zeros < multihash.length && multihash[zeros] == 0) {
            zeros++;
        }
        BigInteger num = new BigInteger(1, multihash);
        StringBuilder sb = new StringBuilder();
        BigInteger base = BigInteger.valueOf(58);
        while (num.compareTo(BigInteger.ZERO) > 0) {
            BigInteger[] divmod = num.divideAndRemainder(base);
            sb.append(BASE58.charAt(divmod[1].intValue()));
            num = divmod[0];
        }
        for (int i = 0; i < zeros; i++) {
            sb.append('1');
        }
        return sb.reverse().toString();
    }
}
