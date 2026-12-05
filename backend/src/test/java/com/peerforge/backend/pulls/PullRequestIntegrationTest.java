package com.peerforge.backend.pulls;

import com.peerforge.backend.git.GitStorageService;
import com.peerforge.backend.p2p.P2PAnnouncementListener;
import com.peerforge.backend.p2p.P2PClient;
import com.peerforge.backend.repositories.CreateRepositoryRequest;
import com.peerforge.backend.repositories.RepositoryResponse;
import com.peerforge.backend.security.AuthDtos;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.TreeFormatter;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.eclipse.jgit.treewalk.TreeWalk;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PullRequestIntegrationTest {

    private static final String PEER_A = "12D3KooWG6eQWbVMG28MyvuZtCHDRGVPwrQytNQAJDTt1SigYKNd";
    private static final String PEER_B = "12D3KooWPr6UouCfWGw1Ag2mybAxZioW8a1sK2NENB9i4Qf1aCBq";

    @TempDir
    static Path tempReposDir;

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:peerforge_pulls;MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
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

    @Autowired
    private GitStorageService gitStorageService;

    @MockitoBean
    private P2PClient p2pClient;

    @MockitoBean
    private P2PAnnouncementListener announcementListener;

    @Test
    void pullRequestsDiffThreeWayMergeCrossPeerConflictAndAuthWork(@TempDir Path workDir) throws Exception {
        when(p2pClient.getNodeInfo()).thenReturn(new P2PClient.NodeInfo(PEER_A, List.of(), List.of(), new byte[32]));

        String baseUrl = "http://localhost:" + port;
        String ownerToken = registerAndLogin(baseUrl, "pr_owner", "ownerPass1");
        String contributorToken = registerAndLogin(baseUrl, "pr_contrib", "contribPass1");
        String outsiderToken = registerAndLogin(baseUrl, "pr_outsider", "outsiderPass1");

        HttpHeaders ownerHeaders = bearerHeaders(ownerToken);
        HttpHeaders contribHeaders = bearerHeaders(contributorToken);
        HttpHeaders outsiderHeaders = bearerHeaders(outsiderToken);

        ResponseEntity<RepositoryResponse> created = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories",
                new HttpEntity<>(new CreateRepositoryRequest("pr-repo", "PR test", PEER_A, null), ownerHeaders),
                RepositoryResponse.class
        );
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String rid = created.getBody().rid();
        String remoteUrl = baseUrl + "/git/" + rid + ".git";

        // 1. Seed base commit, divergent main commit (updates MAIN.txt), clean feature branch (adds FEATURE.txt),
        //    and conflicting branch (edits shared.txt line differently from main).
        Path localWork = workDir.resolve("work");
        RevCommit baseCommit;
        RevCommit mainCommit;
        try (Git git = Git.init().setDirectory(localWork.toFile()).setInitialBranch("main").call()) {
            Files.writeString(localWork.resolve("shared.txt"), "line1\n", StandardCharsets.UTF_8);
            git.add().addFilepattern("shared.txt").call();
            baseCommit = git.commit().setAuthor("Owner", "owner@peerforge.local").setMessage("base").call();

            // feature branch from baseCommit -> adds FEATURE.txt
            git.checkout().setCreateBranch(true).setName("feature").setStartPoint(baseCommit).call();
            Files.writeString(localWork.resolve("FEATURE.txt"), "feature content\n", StandardCharsets.UTF_8);
            git.add().addFilepattern("FEATURE.txt").call();
            git.commit().setAuthor("Contrib", "contrib@peerforge.local").setMessage("feat: add FEATURE.txt").call();

            // conflict branch from baseCommit -> edits shared.txt
            git.checkout().setCreateBranch(true).setName("conflict-branch").setStartPoint(baseCommit).call();
            Files.writeString(localWork.resolve("shared.txt"), "from conflict branch\n", StandardCharsets.UTF_8);
            git.add().addFilepattern("shared.txt").call();
            git.commit().setAuthor("Contrib", "contrib@peerforge.local").setMessage("edit shared conflict").call();

            // main moves ahead -> edits shared.txt AND adds MAIN.txt
            git.checkout().setName("main").call();
            Files.writeString(localWork.resolve("shared.txt"), "from main branch\n", StandardCharsets.UTF_8);
            Files.writeString(localWork.resolve("MAIN.txt"), "main content\n", StandardCharsets.UTF_8);
            git.add().addFilepattern("shared.txt").addFilepattern("MAIN.txt").call();
            mainCommit = git.commit().setAuthor("Owner", "owner@peerforge.local").setMessage("main advance").call();

            git.push()
                    .setRemote(remoteUrl)
                    .setCredentialsProvider(new UsernamePasswordCredentialsProvider("pr_owner", "ownerPass1"))
                    .setRefSpecs(
                            new RefSpec("refs/heads/main:refs/heads/main"),
                            new RefSpec("refs/heads/feature:refs/heads/feature"),
                            new RefSpec("refs/heads/conflict-branch:refs/heads/conflict-branch")
                    )
                    .call();
        }

        // 2. Contributor creates PR #1 (feature -> main) -> 201, sequential prNumber=1
        ResponseEntity<PullRequestDtos.PullRequestResponse> pr1Resp = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/pulls",
                new HttpEntity<>(new PullRequestDtos.CreatePullRequestRequest(
                        "Add FEATURE.txt", "Clean 3-way merge", "feature", null, "main"), contribHeaders),
                PullRequestDtos.PullRequestResponse.class
        );
        assertThat(pr1Resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(pr1Resp.getBody().prNumber()).isEqualTo(1);
        assertThat(pr1Resp.getBody().status()).isEqualTo("OPEN");
        assertThat(pr1Resp.getBody().authorUsername()).isEqualTo("pr_contrib");

        // Diff check
        ResponseEntity<PullRequestDtos.PullRequestDiffResponse> diffResp = restTemplate.exchange(
                baseUrl + "/api/v1/repositories/" + rid + "/pulls/1/diff",
                HttpMethod.GET,
                new HttpEntity<>(contribHeaders),
                PullRequestDtos.PullRequestDiffResponse.class
        );
        assertThat(diffResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(diffResp.getBody().baseOid()).isEqualTo(baseCommit.getName());
        assertThat(diffResp.getBody().commits()).hasSize(1);
        assertThat(diffResp.getBody().commits().get(0).shortMessage()).isEqualTo("feat: add FEATURE.txt");
        assertThat(diffResp.getBody().files()).hasSize(1);
        assertThat(diffResp.getBody().files().get(0).newPath()).isEqualTo("FEATURE.txt");
        assertThat(diffResp.getBody().files().get(0).patch()).contains("+feature content");

        // Comments create & list
        ResponseEntity<PullRequestDtos.PullRequestCommentResponse> commentResp = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/pulls/1/comments",
                new HttpEntity<>(new PullRequestDtos.CreateCommentRequest("Looks good!"), ownerHeaders),
                PullRequestDtos.PullRequestCommentResponse.class
        );
        assertThat(commentResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        ResponseEntity<List<PullRequestDtos.PullRequestCommentResponse>> commentsList = restTemplate.exchange(
                baseUrl + "/api/v1/repositories/" + rid + "/pulls/1/comments",
                HttpMethod.GET,
                new HttpEntity<>(outsiderHeaders),
                new ParameterizedTypeReference<>() {}
        );
        assertThat(commentsList.getBody()).hasSize(1);
        assertThat(commentsList.getBody().get(0).body()).isEqualTo("Looks good!");

        // Non-collaborator outsider gets 403 on merge and close
        ResponseEntity<String> outsiderMerge = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/pulls/1/merge",
                new HttpEntity<>(outsiderHeaders),
                String.class
        );
        assertThat(outsiderMerge.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<String> outsiderClose = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/pulls/1/close",
                new HttpEntity<>(outsiderHeaders),
                String.class
        );
        assertThat(outsiderClose.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // Owner merges PR #1 -> 2-parent merge commit on main
        ResponseEntity<PullRequestDtos.PullRequestResponse> mergedPr1 = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/pulls/1/merge",
                new HttpEntity<>(ownerHeaders),
                PullRequestDtos.PullRequestResponse.class
        );
        assertThat(mergedPr1.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mergedPr1.getBody().status()).isEqualTo("MERGED");
        assertThat(mergedPr1.getBody().mergedBy()).isEqualTo("pr_owner");
        String mergeCommitOid = mergedPr1.getBody().mergedCommitOid();
        assertThat(mergeCommitOid).isNotBlank();

        Path bareRepoPath = gitStorageService.resolveSafeRepoPath(rid);
        try (Repository bareRepo = new FileRepositoryBuilder().setGitDir(bareRepoPath.toFile()).setBare().setMustExist(true).build();
             RevWalk rw = new RevWalk(bareRepo)) {
            RevCommit mc = rw.parseCommit(ObjectId.fromString(mergeCommitOid));
            assertThat(mc.getParentCount()).isEqualTo(2);
            try (TreeWalk tw = TreeWalk.forPath(bareRepo, "FEATURE.txt", mc.getTree())) {
                assertThat(tw).isNotNull();
            }
            try (TreeWalk tw = TreeWalk.forPath(bareRepo, "MAIN.txt", mc.getTree())) {
                assertThat(tw).isNotNull();
            }
        }

        // 3. Cross-peer PR: commit under refs/namespaces/PEER_B/refs/heads/main -> PR #2 merges into local main
        String peerBCommitHex;
        try (Repository bareRepo = new FileRepositoryBuilder().setGitDir(bareRepoPath.toFile()).setBare().setMustExist(true).build();
             ObjectInserter inserter = bareRepo.newObjectInserter();
             RevWalk rw = new RevWalk(bareRepo)) {
            RevCommit currentMain = rw.parseCommit(ObjectId.fromString(mergeCommitOid));
            ObjectId peerBlob = inserter.insert(Constants.OBJ_BLOB, "from peer B\n".getBytes(StandardCharsets.UTF_8));
            TreeFormatter tf = new TreeFormatter();
            tf.append("PEER_B.txt", FileMode.REGULAR_FILE, peerBlob);
            // Include existing files or branch from baseCommit so 3-way merge adds PEER_B.txt cleanly
            CommitBuilder cb = new CommitBuilder();
            cb.setParentId(baseCommit.getId());
            // Copy base tree + PEER_B.txt
            TreeFormatter peerTree = new TreeFormatter();
            try (TreeWalk baseTw = TreeWalk.forPath(bareRepo, "shared.txt", baseCommit.getTree())) {
                peerTree.append("PEER_B.txt", FileMode.REGULAR_FILE, peerBlob);
                peerTree.append("shared.txt", FileMode.REGULAR_FILE, baseTw.getObjectId(0));
            }
            cb.setTreeId(inserter.insert(peerTree));
            PersonIdent peerIdent = new PersonIdent("PeerB", "peerb@peerforge.local");
            cb.setAuthor(peerIdent);
            cb.setCommitter(peerIdent);
            cb.setMessage("feat: cross-peer contribution\n");
            peerBCommitHex = inserter.insert(cb).getName();
            inserter.flush();
            assertThat(currentMain).isNotNull();
        }
        gitStorageService.updateNamespacedRef(rid, PEER_B, "refs/heads/main", peerBCommitHex);

        ResponseEntity<PullRequestDtos.PullRequestResponse> pr2Resp = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/pulls",
                new HttpEntity<>(new PullRequestDtos.CreatePullRequestRequest(
                        "Cross-peer PR", null, "main", PEER_B, "main"), ownerHeaders),
                PullRequestDtos.PullRequestResponse.class
        );
        assertThat(pr2Resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(pr2Resp.getBody().prNumber()).isEqualTo(2);
        assertThat(pr2Resp.getBody().sourcePeerId()).isEqualTo(PEER_B);

        ResponseEntity<PullRequestDtos.PullRequestResponse> mergedPr2 = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/pulls/2/merge",
                new HttpEntity<>(ownerHeaders),
                PullRequestDtos.PullRequestResponse.class
        );
        assertThat(mergedPr2.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mergedPr2.getBody().status()).isEqualTo("MERGED");
        String afterCrossPeerOid = mergedPr2.getBody().mergedCommitOid();

        try (Repository bareRepo = new FileRepositoryBuilder().setGitDir(bareRepoPath.toFile()).setBare().setMustExist(true).build();
             RevWalk rw = new RevWalk(bareRepo)) {
            RevCommit mc = rw.parseCommit(ObjectId.fromString(afterCrossPeerOid));
            try (TreeWalk tw = TreeWalk.forPath(bareRepo, "PEER_B.txt", mc.getTree())) {
                assertThat(tw).isNotNull();
            }
        }

        // 4. Conflict detection: PR #3 (conflict-branch -> main) -> 409 Conflict, main untouched
        ResponseEntity<PullRequestDtos.PullRequestResponse> pr3Resp = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/pulls",
                new HttpEntity<>(new PullRequestDtos.CreatePullRequestRequest(
                        "Conflicting PR", null, "conflict-branch", null, "main"), contribHeaders),
                PullRequestDtos.PullRequestResponse.class
        );
        assertThat(pr3Resp.getBody().prNumber()).isEqualTo(3);

        ResponseEntity<String> conflictMerge = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/pulls/3/merge",
                new HttpEntity<>(ownerHeaders),
                String.class
        );
        assertThat(conflictMerge.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(conflictMerge.getBody()).contains("shared.txt");

        try (Repository bareRepo = new FileRepositoryBuilder().setGitDir(bareRepoPath.toFile()).setBare().setMustExist(true).build()) {
            assertThat(bareRepo.exactRef("refs/heads/main").getObjectId().getName()).isEqualTo(afterCrossPeerOid);
            assertThat(mainCommit.getName()).isNotEqualTo(afterCrossPeerOid);
        }

        // 5. Author can close PR #3 -> status=CLOSED
        ResponseEntity<PullRequestDtos.PullRequestResponse> closedPr3 = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/pulls/3/close",
                new HttpEntity<>(contribHeaders),
                PullRequestDtos.PullRequestResponse.class
        );
        assertThat(closedPr3.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(closedPr3.getBody().status()).isEqualTo("CLOSED");

        // List with ?status=MERGED returns 2 PRs
        ResponseEntity<List<PullRequestDtos.PullRequestResponse>> mergedList = restTemplate.exchange(
                baseUrl + "/api/v1/repositories/" + rid + "/pulls?status=MERGED",
                HttpMethod.GET,
                new HttpEntity<>(ownerHeaders),
                new ParameterizedTypeReference<>() {}
        );
        assertThat(mergedList.getBody()).hasSize(2);
    }

    @Test
    void concurrentPrCreationFastForwardAndSquashMergeWork(@TempDir Path workDir) throws Exception {
        when(p2pClient.getNodeInfo()).thenReturn(new P2PClient.NodeInfo(PEER_A, List.of(), List.of(), new byte[32]));

        String baseUrl = "http://localhost:" + port;
        String ownerToken = registerAndLogin(baseUrl, "strat_owner", "ownerPass1");
        HttpHeaders ownerHeaders = bearerHeaders(ownerToken);

        ResponseEntity<RepositoryResponse> created = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories",
                new HttpEntity<>(new CreateRepositoryRequest("strategy-repo", "Strategies", PEER_A, null), ownerHeaders),
                RepositoryResponse.class
        );
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String rid = created.getBody().rid();
        String remoteUrl = baseUrl + "/git/" + rid + ".git";

        Path localWork = workDir.resolve("strat-work");
        RevCommit c1;
        RevCommit cMain2;
        RevCommit cLinear;
        try (Git git = Git.init().setDirectory(localWork.toFile()).setInitialBranch("main").call()) {
            Files.writeString(localWork.resolve("base.txt"), "base\n", StandardCharsets.UTF_8);
            git.add().addFilepattern("base.txt").call();
            c1 = git.commit().setAuthor("Owner", "owner@peerforge.local").setMessage("c1").call();

            // Diverged branch from c1
            git.checkout().setCreateBranch(true).setName("diverged").setStartPoint(c1).call();
            Files.writeString(localWork.resolve("div.txt"), "diverged\n", StandardCharsets.UTF_8);
            git.add().addFilepattern("div.txt").call();
            git.commit().setAuthor("Owner", "owner@peerforge.local").setMessage("diverged").call();

            // Advance main to cMain2
            git.checkout().setName("main").call();
            Files.writeString(localWork.resolve("main2.txt"), "main2\n", StandardCharsets.UTF_8);
            git.add().addFilepattern("main2.txt").call();
            cMain2 = git.commit().setAuthor("Owner", "owner@peerforge.local").setMessage("main2").call();

            // Linear branch on top of cMain2
            git.checkout().setCreateBranch(true).setName("ff-linear").setStartPoint(cMain2).call();
            Files.writeString(localWork.resolve("linear.txt"), "linear\n", StandardCharsets.UTF_8);
            git.add().addFilepattern("linear.txt").call();
            cLinear = git.commit().setAuthor("Owner", "owner@peerforge.local").setMessage("linear").call();

            // Squash branch with 2 commits from c1
            git.checkout().setCreateBranch(true).setName("squash-branch").setStartPoint(c1).call();
            Files.writeString(localWork.resolve("sq1.txt"), "sq1\n", StandardCharsets.UTF_8);
            git.add().addFilepattern("sq1.txt").call();
            git.commit().setAuthor("Owner", "owner@peerforge.local").setMessage("sq1").call();
            Files.writeString(localWork.resolve("sq2.txt"), "sq2\n", StandardCharsets.UTF_8);
            git.add().addFilepattern("sq2.txt").call();
            git.commit().setAuthor("Owner", "owner@peerforge.local").setMessage("sq2").call();

            git.push()
                    .setRemote(remoteUrl)
                    .setCredentialsProvider(new UsernamePasswordCredentialsProvider("strat_owner", "ownerPass1"))
                    .setRefSpecs(
                            new RefSpec("refs/heads/main:refs/heads/main"),
                            new RefSpec("refs/heads/diverged:refs/heads/diverged"),
                            new RefSpec("refs/heads/ff-linear:refs/heads/ff-linear"),
                            new RefSpec("refs/heads/squash-branch:refs/heads/squash-branch")
                    )
                    .call();
        }

        // 1. Concurrent PR creation (5 threads) -> distinct sequential PR numbers 1..5
        int threads = 5;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch gate = new CountDownLatch(1);
        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final int idx = i;
            tasks.add(() -> {
                gate.await(5, TimeUnit.SECONDS);
                ResponseEntity<PullRequestDtos.PullRequestResponse> resp = restTemplate.postForEntity(
                        baseUrl + "/api/v1/repositories/" + rid + "/pulls",
                        new HttpEntity<>(new PullRequestDtos.CreatePullRequestRequest(
                                "Concurrent PR " + idx, null, "ff-linear", null, "main"), ownerHeaders),
                        PullRequestDtos.PullRequestResponse.class
                );
                assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
                return resp.getBody().prNumber();
            });
        }
        List<Future<Integer>> futures = new ArrayList<>();
        for (Callable<Integer> t : tasks) {
            futures.add(pool.submit(t));
        }
        gate.countDown();
        Set<Integer> numbers = new HashSet<>();
        for (Future<Integer> f : futures) {
            numbers.add(f.get(10, TimeUnit.SECONDS));
        }
        pool.shutdownNow();
        assertThat(numbers).containsExactlyInAnyOrder(1, 2, 3, 4, 5);

        // 2. FAST_FORWARD rejected (409) when target has diverged
        ResponseEntity<PullRequestDtos.PullRequestResponse> divPr = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/pulls",
                new HttpEntity<>(new PullRequestDtos.CreatePullRequestRequest(
                        "Diverged PR", null, "diverged", null, "main"), ownerHeaders),
                PullRequestDtos.PullRequestResponse.class
        );
        int divPrNum = divPr.getBody().prNumber();
        ResponseEntity<String> ffRejected = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/pulls/" + divPrNum + "/merge",
                new HttpEntity<>(new PullRequestDtos.MergePullRequestRequest(PullRequestDtos.MergeStrategyType.FAST_FORWARD), ownerHeaders),
                String.class
        );
        assertThat(ffRejected.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        // 3. FAST_FORWARD succeeds when linear -> main advances directly to cLinear
        ResponseEntity<PullRequestDtos.PullRequestResponse> ffOk = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/pulls/1/merge",
                new HttpEntity<>(new PullRequestDtos.MergePullRequestRequest(PullRequestDtos.MergeStrategyType.FAST_FORWARD), ownerHeaders),
                PullRequestDtos.PullRequestResponse.class
        );
        assertThat(ffOk.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ffOk.getBody().status()).isEqualTo("MERGED");
        assertThat(ffOk.getBody().mergedCommitOid()).isEqualTo(cLinear.getName());

        // 4. SQUASH merge creates a single-parent commit on main with merged tree (sq1.txt, sq2.txt, linear.txt)
        ResponseEntity<PullRequestDtos.PullRequestResponse> sqPr = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/pulls",
                new HttpEntity<>(new PullRequestDtos.CreatePullRequestRequest(
                        "Squash PR", null, "squash-branch", null, "main"), ownerHeaders),
                PullRequestDtos.PullRequestResponse.class
        );
        int sqPrNum = sqPr.getBody().prNumber();
        ResponseEntity<PullRequestDtos.PullRequestResponse> sqMerged = restTemplate.postForEntity(
                baseUrl + "/api/v1/repositories/" + rid + "/pulls/" + sqPrNum + "/merge",
                new HttpEntity<>(new PullRequestDtos.MergePullRequestRequest(PullRequestDtos.MergeStrategyType.SQUASH), ownerHeaders),
                PullRequestDtos.PullRequestResponse.class
        );
        assertThat(sqMerged.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(sqMerged.getBody().status()).isEqualTo("MERGED");
        String squashOid = sqMerged.getBody().mergedCommitOid();

        Path bareRepoPath = gitStorageService.resolveSafeRepoPath(rid);
        try (Repository bareRepo = new FileRepositoryBuilder().setGitDir(bareRepoPath.toFile()).setBare().setMustExist(true).build();
             RevWalk rw = new RevWalk(bareRepo)) {
            RevCommit sqCommit = rw.parseCommit(ObjectId.fromString(squashOid));
            assertThat(sqCommit.getParentCount()).isEqualTo(1);
            assertThat(sqCommit.getParent(0).getId()).isEqualTo(cLinear.getId());
            try (TreeWalk tw = TreeWalk.forPath(bareRepo, "sq2.txt", sqCommit.getTree())) {
                assertThat(tw).isNotNull();
            }
            try (TreeWalk tw = TreeWalk.forPath(bareRepo, "linear.txt", sqCommit.getTree())) {
                assertThat(tw).isNotNull();
            }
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

    private static HttpHeaders bearerHeaders(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }
}
