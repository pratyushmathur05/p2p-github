package com.peerforge.cli;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class PeerForgeCliTest {

    private static final String PEER_A = "12D3KooWG6eQWbVMG28MyvuZtCHDRGVPwrQytNQAJDTt1SigYKNd";
    private static final String PEER_B = "12D3KooWPr6UouCfWGw1Ag2mybAxZioW8a1sK2NENB9i4Qf1aCBq";
    private static final String RID = "a".repeat(64);
    private static final String OID = "b".repeat(40);

    private HttpServer server;
    private String baseUrl;
    private final AtomicInteger p2pStatusCode = new AtomicInteger(200);
    private final AtomicReference<String> lastCreateBody = new AtomicReference<>();
    private final AtomicReference<String> lastQuery = new AtomicReference<>();
    private final AtomicReference<String> lastAuthHeader = new AtomicReference<>();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        server.createContext("/api/v1/auth/register", ex -> {
            String reqBody = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if ("POST".equals(ex.getRequestMethod()) && reqBody.contains("alice")) {
                writeJson(ex, 201, """
                        {"username":"alice","role":"USER","createdAt":"2026-12-05T10:00:00Z"}
                        """);
                return;
            }
            writeJson(ex, 409, """
                    {"status":409,"error":"Conflict","message":"Username already exists"}
                    """);
        });

        server.createContext("/api/v1/auth/login", ex -> {
            String reqBody = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if ("POST".equals(ex.getRequestMethod()) && reqBody.contains("secret123")) {
                writeJson(ex, 200, """
                        {"token":"jwt-test-token-123","tokenType":"Bearer","username":"alice","expiresIn":86400}
                        """);
                return;
            }
            writeJson(ex, 401, """
                    {"status":401,"error":"Unauthorized","message":"Invalid username or password"}
                    """);
        });

        server.createContext("/api/v1/p2p/status", ex -> {
            lastAuthHeader.set(ex.getRequestHeaders().getFirst("Authorization"));
            if (p2pStatusCode.get() != 200) {
                writeJson(ex, p2pStatusCode.get(), """
                        {"status":500,"error":"Internal Server Error","message":"P2P node offline"}
                        """);
                return;
            }
            writeJson(ex, 200, """
                    {"peerId":"%s","listenAddrs":["/ip4/127.0.0.1/tcp/4001/p2p/%s"],"connectedPeers":["%s"]}
                    """.formatted(PEER_A, PEER_A, PEER_B));
        });

        server.createContext("/api/v1/repositories", ex -> {
            String path = ex.getRequestURI().getPath();
            lastQuery.set(ex.getRequestURI().getRawQuery());

            if ("POST".equals(ex.getRequestMethod()) && "/api/v1/repositories".equals(path)) {
                String reqBody = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                lastCreateBody.set(reqBody);
                if (reqBody.contains("conflict-repo")) {
                    writeJson(ex, 409, """
                            {"status":409,"error":"Conflict","message":"Repository already exists"}
                            """);
                    return;
                }
                writeJson(ex, 201, """
                        {"rid":"%s","name":"demo-repo","description":"Test","creatorPeerId":"%s","identityDocumentJson":"{}","createdAt":"2026-12-05T10:00:00Z","updatedAt":"2026-12-05T10:00:00Z"}
                        """.formatted(RID, PEER_A));
                return;
            }

            if ("GET".equals(ex.getRequestMethod()) && "/api/v1/repositories".equals(path)) {
                writeJson(ex, 200, """
                        [{"rid":"%s","name":"demo-repo","description":"Test","creatorPeerId":"%s","identityDocumentJson":"{}","createdAt":"2026-12-05T10:00:00Z","updatedAt":"2026-12-05T10:00:00Z"}]
                        """.formatted(RID, PEER_A));
                return;
            }

            if ("GET".equals(ex.getRequestMethod()) && path.equals("/api/v1/repositories/" + RID)) {
                writeJson(ex, 200, """
                        {"rid":"%s","name":"demo-repo","description":"Test","creatorPeerId":"%s","identityDocumentJson":"{}","createdAt":"2026-12-05T10:00:00Z","updatedAt":"2026-12-05T10:00:00Z"}
                        """.formatted(RID, PEER_A));
                return;
            }

            if ("GET".equals(ex.getRequestMethod()) && path.equals("/api/v1/repositories/" + RID + "/refs")) {
                writeJson(ex, 200, """
                        [{"peerId":"%s","refName":"refs/heads/main","objectId":"%s"}]
                        """.formatted(PEER_A, OID));
                return;
            }

            if ("POST".equals(ex.getRequestMethod()) && path.equals("/api/v1/repositories/" + RID + "/announce")) {
                writeJson(ex, 200, """
                        {"rid":"%s","peerId":"%s","refsDigest":"%s","refCount":1}
                        """.formatted(RID, PEER_A, "c".repeat(64)));
                return;
            }

            if ("POST".equals(ex.getRequestMethod()) && path.equals("/api/v1/repositories/" + RID + "/sync")) {
                writeJson(ex, 200, """
                        {"rid":"%s","syncedPeers":["%s"],"refsUpdated":1}
                        """.formatted(RID, PEER_B));
                return;
            }

            writeJson(ex, 404, """
                    {"status":404,"error":"Not Found","message":"Repository not found"}
                    """);
        });

        server.start();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void p2pStatusAndJsonModeWork() {
        ExecResult res = exec("--api-url", baseUrl, "p2p", "status");
        assertThat(res.exitCode()).isZero();
        assertThat(res.out()).contains("Peer ID: " + PEER_A);
        assertThat(res.out()).contains(PEER_B);

        ExecResult jsonRes = exec("--api-url", baseUrl, "--json", "p2p", "status");
        assertThat(jsonRes.exitCode()).isZero();
        assertThat(jsonRes.out()).contains("\"peerId\" : \"" + PEER_A + "\"");
    }

    @Test
    void repoCreateWithAutoAndExplicitPeerIdAndClearFailure() {
        ExecResult autoRes = exec("--api-url", baseUrl, "repo", "create", "demo-repo", "--description", "Test");
        assertThat(autoRes.exitCode()).isZero();
        assertThat(autoRes.out()).contains("RID:        " + RID);
        assertThat(autoRes.out()).contains("Git Remote: " + baseUrl + "/git/" + RID + ".git");
        assertThat(lastCreateBody.get()).contains(PEER_A);

        ExecResult explicitRes = exec("--api-url", baseUrl, "repo", "create", "demo-repo", "--creator-peer-id", PEER_B);
        assertThat(explicitRes.exitCode()).isZero();
        assertThat(lastCreateBody.get()).contains(PEER_B);

        // When /api/v1/p2p/status fails and --creator-peer-id is omitted, show actionable message
        p2pStatusCode.set(500);
        ExecResult failRes = exec("--api-url", baseUrl, "repo", "create", "demo-repo");
        assertThat(failRes.exitCode()).isNotZero();
        assertThat(failRes.err()).contains("--creator-peer-id");
    }

    @Test
    void repoListGetRefsAnnounceAndSyncWork() {
        ExecResult listRes = exec("--api-url", baseUrl, "repo", "list");
        assertThat(listRes.exitCode()).isZero();
        assertThat(listRes.out()).contains(RID).contains("demo-repo");

        ExecResult getRes = exec("--api-url", baseUrl, "repo", "get", RID);
        assertThat(getRes.exitCode()).isZero();
        assertThat(getRes.out()).contains("Clone URL:   " + baseUrl + "/git/" + RID + ".git");

        ExecResult refsRes = exec("--api-url", baseUrl, "repo", "refs", RID, "--peer-id", PEER_A);
        assertThat(refsRes.exitCode()).isZero();
        assertThat(refsRes.out()).contains("refs/heads/main").contains(OID);
        assertThat(lastQuery.get()).isEqualTo("peerId=" + PEER_A);

        ExecResult annRes = exec("--api-url", baseUrl, "repo", "announce", RID);
        assertThat(annRes.exitCode()).isZero();
        assertThat(annRes.out()).contains("Ref Count:   1");

        ExecResult syncRes = exec("--api-url", baseUrl, "repo", "sync", RID, "--peer-id", PEER_B);
        assertThat(syncRes.exitCode()).isZero();
        assertThat(syncRes.out()).contains("Synced Peers: " + PEER_B).contains("Refs Updated: 1");
        assertThat(lastQuery.get()).isEqualTo("peerId=" + PEER_B);
    }

    @Test
    void errorHandlingForHttpErrorsInvalidUrlAndUnreachableServer() {
        ExecResult notFound = exec("--api-url", baseUrl, "repo", "get", "0".repeat(64));
        assertThat(notFound.exitCode()).isNotZero();
        assertThat(notFound.err()).contains("HTTP 404: Repository not found");
        assertThat(notFound.err()).doesNotContain("Exception");

        ExecResult conflict = exec("--api-url", baseUrl, "repo", "create", "conflict-repo", "--creator-peer-id", PEER_A);
        assertThat(conflict.exitCode()).isNotZero();
        assertThat(conflict.err()).contains("HTTP 409: Repository already exists");

        ExecResult badUrl = exec("--api-url", "not-a-url", "p2p", "status");
        assertThat(badUrl.exitCode()).isNotZero();
        assertThat(badUrl.err()).contains("Invalid --api-url");

        server.stop(0);
        server = null;
        ExecResult unreachable = exec("--api-url", baseUrl, "p2p", "status");
        assertThat(unreachable.exitCode()).isNotZero();
        assertThat(unreachable.err()).contains("Unable to reach PeerForge backend");
    }

    @Test
    void authRegisterLoginAndBearerTokenPropagationWork() {
        ExecResult regRes = exec("--api-url", baseUrl, "auth", "register", "--username", "alice", "--password", "secret123");
        assertThat(regRes.exitCode()).isZero();
        assertThat(regRes.out()).contains("Username: alice").contains("Role:     USER");

        ExecResult loginRes = exec("--api-url", baseUrl, "auth", "login", "--username", "alice", "--password", "secret123");
        assertThat(loginRes.exitCode()).isZero();
        assertThat(loginRes.out()).contains("jwt-test-token-123").contains("PEERFORGE_TOKEN");

        ExecResult authedStatus = exec("--api-url", baseUrl, "--token", "jwt-test-token-123", "p2p", "status");
        assertThat(authedStatus.exitCode()).isZero();
        assertThat(lastAuthHeader.get()).isEqualTo("Bearer jwt-test-token-123");
    }

    private ExecResult exec(String... args) {
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        CommandLine cmd = PeerForgeCli.buildCommandLine();
        cmd.setOut(new PrintWriter(out, true));
        cmd.setErr(new PrintWriter(err, true));
        int code = cmd.execute(args);
        return new ExecResult(code, out.toString(), err.toString());
    }

    private static void writeJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    private record ExecResult(int exitCode, String out, String err) {
    }
}
