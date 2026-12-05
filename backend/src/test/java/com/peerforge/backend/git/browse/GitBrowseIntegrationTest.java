package com.peerforge.backend.git.browse;

import com.peerforge.backend.git.GitStorageService;
import com.peerforge.backend.repositories.CreateRepositoryRequest;
import com.peerforge.backend.repositories.RepositoryPeerEntity;
import com.peerforge.backend.repositories.RepositoryPeerStore;
import com.peerforge.backend.repositories.RepositoryResponse;
import com.peerforge.backend.repositories.RepositoryService;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.TreeFormatter;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class GitBrowseIntegrationTest {

    private static final String PEER_A = "12D3KooWG6eQWbVMG28MyvuZtCHDRGVPwrQytNQAJDTt1SigYKNd";
    private static final String PEER_B = "12D3KooWPr6UouCfWGw1Ag2mybAxZioW8a1sK2NENB9i4Qf1aCBq";

    @TempDir
    static Path tempReposDir;

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:peerforge_browse;MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        registry.add("spring.datasource.driverClassName", () -> "org.h2.Driver");
        registry.add("spring.datasource.username", () -> "sa");
        registry.add("spring.datasource.password", () -> "");
        registry.add("peerforge.storage.repositories-dir", () -> tempReposDir.toString());
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private RepositoryService repositoryService;

    @Autowired
    private GitStorageService gitStorageService;

    @Autowired
    private RepositoryPeerStore peerStore;

    @Test
    void emptyRepoReturnsEmptyArraysForCommitsAndTree() throws Exception {
        RepositoryResponse repo = repositoryService.createRepository(
                new CreateRepositoryRequest("empty-repo", "Empty", PEER_A, "0123456789abcdef0123456789abcdef"));

        mockMvc.perform(get("/api/v1/repositories/" + repo.rid() + "/commits").with(user("alice")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));

        mockMvc.perform(get("/api/v1/repositories/" + repo.rid() + "/tree").with(user("alice")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void browsesCommitsTreeBlobsNamespacesAndPeersAndRejectsTraversal() throws Exception {
        RepositoryResponse created = repositoryService.createRepository(
                new CreateRepositoryRequest("browse-repo", "Browse test", PEER_A, "fedcba9876543210fedcba9876543210"));
        String rid = created.rid();
        Path repoPath = gitStorageService.resolveSafeRepoPath(rid);

        String commit1Hex;
        String commit2Hex;
        String peerBCommitHex;
        try (Repository repo = new FileRepositoryBuilder().setGitDir(repoPath.toFile()).setBare().setMustExist(true).build();
             ObjectInserter inserter = repo.newObjectInserter()) {
            PersonIdent alice = new PersonIdent("Alice", "alice@peerforge.local");

            // Commit 1: README.md
            ObjectId readme1 = inserter.insert(Constants.OBJ_BLOB, "v1\n".getBytes(StandardCharsets.UTF_8));
            TreeFormatter root1 = new TreeFormatter();
            root1.append("README.md", FileMode.REGULAR_FILE, readme1);
            ObjectId tree1 = inserter.insert(root1);

            CommitBuilder c1 = new CommitBuilder();
            c1.setTreeId(tree1);
            c1.setAuthor(alice);
            c1.setCommitter(alice);
            c1.setMessage("initial commit\n");
            commit1Hex = inserter.insert(c1).getName();

            // Commit 2: README.md + src/App.java + assets/logo.bin (binary with NUL byte)
            ObjectId readme2 = inserter.insert(Constants.OBJ_BLOB, "# PeerForge\n".getBytes(StandardCharsets.UTF_8));
            ObjectId appBlob = inserter.insert(Constants.OBJ_BLOB, "class App {}\n".getBytes(StandardCharsets.UTF_8));
            ObjectId binBlob = inserter.insert(Constants.OBJ_BLOB, new byte[]{0x00, 0x01, 0x02, 0x7F});

            TreeFormatter srcTree = new TreeFormatter();
            srcTree.append("App.java", FileMode.REGULAR_FILE, appBlob);
            ObjectId srcTreeId = inserter.insert(srcTree);

            TreeFormatter assetsTree = new TreeFormatter();
            assetsTree.append("logo.bin", FileMode.REGULAR_FILE, binBlob);
            ObjectId assetsTreeId = inserter.insert(assetsTree);

            TreeFormatter root2 = new TreeFormatter();
            root2.append("README.md", FileMode.REGULAR_FILE, readme2);
            root2.append("assets", FileMode.TREE, assetsTreeId);
            root2.append("src", FileMode.TREE, srcTreeId);
            ObjectId tree2 = inserter.insert(root2);

            CommitBuilder c2 = new CommitBuilder();
            c2.setParentId(ObjectId.fromString(commit1Hex));
            c2.setTreeId(tree2);
            c2.setAuthor(alice);
            c2.setCommitter(alice);
            c2.setMessage("feat: add src and binary asset\n\ndetailed body");
            commit2Hex = inserter.insert(c2).getName();

            // Peer B namespace commit
            ObjectId bobBlob = inserter.insert(Constants.OBJ_BLOB, "from bob\n".getBytes(StandardCharsets.UTF_8));
            TreeFormatter bobTree = new TreeFormatter();
            bobTree.append("BOB.txt", FileMode.REGULAR_FILE, bobBlob);
            CommitBuilder cb = new CommitBuilder();
            cb.setTreeId(inserter.insert(bobTree));
            cb.setAuthor(new PersonIdent("Bob", "bob@peerforge.local"));
            cb.setCommitter(new PersonIdent("Bob", "bob@peerforge.local"));
            cb.setMessage("bob branch\n");
            peerBCommitHex = inserter.insert(cb).getName();

            inserter.flush();
        }

        gitStorageService.updateNamespacedRef(rid, PEER_A, "refs/heads/main", commit2Hex);
        gitStorageService.updateNamespacedRef(rid, PEER_B, "refs/heads/main", peerBCommitHex);
        peerStore.save(new RepositoryPeerEntity(
                UUID.randomUUID(), rid, PEER_A, "a".repeat(64),
                "{\"version\":1,\"rid\":\"" + rid + "\",\"peerId\":\"" + PEER_A + "\",\"timestamp\":1790000000,\"nonce\":\"" + "0".repeat(32) + "\",\"refs\":{\"refs/heads/main\":\"" + commit2Hex + "\"},\"signature\":\"sig\"}",
                OffsetDateTime.now(ZoneOffset.UTC)
        ));

        // 1. Commits list, order, and limit/offset
        mockMvc.perform(get("/api/v1/repositories/" + rid + "/commits")
                        .with(user("alice"))
                        .param("peerId", PEER_A)
                        .param("limit", "1")
                        .param("offset", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].oid").value(commit2Hex))
                .andExpect(jsonPath("$[0].shortMessage").value("feat: add src and binary asset"))
                .andExpect(jsonPath("$[0].authorName").value("Alice"))
                .andExpect(jsonPath("$[0].parentOids[0]").value(commit1Hex));

        mockMvc.perform(get("/api/v1/repositories/" + rid + "/commits")
                        .with(user("alice"))
                        .param("peerId", PEER_A)
                        .param("limit", "1")
                        .param("offset", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].oid").value(commit1Hex));

        // 2. Root tree (directories sorted first) and subdirectory tree
        mockMvc.perform(get("/api/v1/repositories/" + rid + "/tree").with(user("alice")).param("peerId", PEER_A))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(3)))
                .andExpect(jsonPath("$[0].name").value("assets"))
                .andExpect(jsonPath("$[0].type").value("TREE"))
                .andExpect(jsonPath("$[1].name").value("src"))
                .andExpect(jsonPath("$[1].type").value("TREE"))
                .andExpect(jsonPath("$[2].name").value("README.md"))
                .andExpect(jsonPath("$[2].type").value("BLOB"));

        mockMvc.perform(get("/api/v1/repositories/" + rid + "/tree")
                        .with(user("alice"))
                        .param("peerId", PEER_A)
                        .param("path", "src"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].path").value("src/App.java"))
                .andExpect(jsonPath("$[0].type").value("BLOB"));

        // Path traversal and missing path
        mockMvc.perform(get("/api/v1/repositories/" + rid + "/tree").with(user("alice")).param("path", "../etc"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/repositories/" + rid + "/tree").with(user("alice")).param("path", "missing-dir"))
                .andExpect(status().isNotFound());

        // 3. Text blob, binary blob, and missing file
        mockMvc.perform(get("/api/v1/repositories/" + rid + "/blob")
                        .with(user("alice"))
                        .param("peerId", PEER_A)
                        .param("path", "src/App.java"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.binary").value(false))
                .andExpect(jsonPath("$.truncated").value(false))
                .andExpect(jsonPath("$.content").value("class App {}\n"));

        mockMvc.perform(get("/api/v1/repositories/" + rid + "/blob")
                        .with(user("alice"))
                        .param("peerId", PEER_A)
                        .param("path", "assets/logo.bin"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.binary").value(true))
                .andExpect(jsonPath("$.content").value(nullValue()));

        mockMvc.perform(get("/api/v1/repositories/" + rid + "/blob")
                        .with(user("alice"))
                        .param("peerId", PEER_A)
                        .param("path", "does-not-exist.txt"))
                .andExpect(status().isNotFound());

        // 4. Specific peerId namespace (Peer B)
        mockMvc.perform(get("/api/v1/repositories/" + rid + "/blob")
                        .with(user("alice"))
                        .param("peerId", PEER_B)
                        .param("path", "BOB.txt"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("from bob\n"));

        // 5. Peers list (includes DB-tracked PEER_A and disk-only PEER_B)
        mockMvc.perform(get("/api/v1/repositories/" + rid + "/peers").with(user("alice")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].peerId").value(PEER_A))
                .andExpect(jsonPath("$[0].lastSigrefTimestamp").value(1790000000))
                .andExpect(jsonPath("$[1].peerId").value(PEER_B))
                .andExpect(jsonPath("$[1].hasLocalNamespace").value(true));
    }

    @Test
    void corsAllowsConfiguredOriginAndRejectsUnallowedOrigin() throws Exception {
        mockMvc.perform(options("/api/v1/repositories")
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"));

        mockMvc.perform(options("/api/v1/repositories")
                        .header("Origin", "http://evil.example")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }
}
