# PeerForge

PeerForge is a hybrid, local-first, decentralized Git hosting and collaboration platform combining a Go/libp2p peer-to-peer networking engine, a Java/Spring Boot Git storage and REST backend, a Picocli CLI, and a React + TypeScript web UI.

---

## Architecture

```text
+-------------------------------------------------------------------+
|                        PeerForge Node Host                        |
|                                                                   |
|  +-----------------------+          +---------------------------+ |
|  |   frontend/ (React)   |  HTTP    |   backend/ (Java 17)      | |
|  | - Vite + TypeScript   | -------> | - Spring Boot 3 REST API  | |
|  | - Code, PRs, Peers UI |          | - Spring Security + JWT   | |
|  +-----------------------+          | - PostgreSQL + Flyway     | |
|                                     | - RFC 8785 RID & sigrefs  | |
|  +-----------------------+  HTTP    | - JGit bare repos & packs | |
|  |   cli/ (Picocli)      | -------> | - Git Smart-HTTP (/git/*) | |
|  +-----------------------+          +-------------+-------------+ |
|                                                   |               |
|                                     gRPC (127.0.0.1:9090 / 9091)  |
|                                                   |               |
|                                     +-------------v-------------+ |
|                                     |      p2p-node/ (Go)       | |
|                                     | - Ed25519 identity        | |
|                                     | - Kademlia DHT & Rendezvous|
|                                     | - GossipSub announcements | |
|                                     | - Relay v2, AutoNAT, DCUtR| |
|                                     | - /peerforge/git/1.0.0    | |
|                                     +-------------+-------------+ |
+---------------------------------------------------|---------------+
                                                    |
                       libp2p (TLS/Noise, DHT, GossipSub, Circuit Relay)
                                                    v
                                              Remote Peers
```

- **`proto/peerforge/p2p/v1/p2p.proto`**: Shared Protocol Buffers / gRPC contract (`P2PNodeService` and `GitTransferBackend`) strictly on loopback (`127.0.0.1`).
- **`p2p-node/`** (Go 1.26+ / `go-libp2p`): Ed25519 peer identity, Kademlia DHT (`/peerforge`), Rendezvous discovery (`/peerforge/v1/peers`), GossipSub announcements (`/peerforge/v1/nodes`, `/peerforge/v1/repositories`), Circuit Relay v2, AutoNAT, DCUtR hole-punching, and chunked `/peerforge/git/1.0.0` packfile streaming.
- **`backend/`** (Java 17 / Spring Boot 3.4 / PostgreSQL / Flyway / JGit): JWT authentication + Git Basic auth, RFC 8785 deterministic Repository IDs (RIDs), Ed25519-signed reference inventories (`sigrefs`), bare Git storage (`<repositories-dir>/<RID>.git`), peer namespaces (`refs/namespaces/<peerId>/...`), Git Smart-HTTP (`/git/{rid}.git`), code browsing, Pull Requests (diff + merge strategies + comments), and collaborator/policy management.
- **`cli/`** (Java 17 / Picocli): Command-line client (`peerforge-cli.jar`) for registration/login, P2P node status, and repository/replication management.
- **`frontend/`** (React 18 / TypeScript / Vite): Web UI for auth, P2P network status, repository creation/browsing, commits, Pull Requests (unified diffs, comments, `MERGE_COMMIT` / `FAST_FORWARD` / `SQUASH` merges), peers, and collaborators/settings.
- **`desktop/`** (Electron 33 / TypeScript): Zero-install Desktop App & process manager bundling `p2p-node.exe`, a minimal `jlink` JDK 17 JRE (`jre/`), `peerforge-backend.jar` (`desktop` profile with file-backed H2), and `frontend-dist/` into a standalone portable Windows executable (`PeerForge 0.1.0.exe`).

---

## Key Capabilities

- **Decentralized Discovery & NAT Traversal:** Kademlia DHT (`/peerforge`), Rendezvous peer discovery (`/peerforge/v1/peers`), GossipSub announcements, and Circuit Relay v2 + AutoNAT + DCUtR hole-punching.
- **Cryptographic Repository Identity & Integrity:** Deterministic 64-hex RFC 8785 Repository IDs (`peerforge:repo-id:v1\0`) and Ed25519-signed reference inventories (`sigrefs`, `peerforge:sigref:v1\0`) verified on replication.
- **Chunked P2P Packfile Replication:** Streams `sigref_json` and bounded Git packfile chunks over `/peerforge/git/1.0.0` and loopback gRPC (supporting repositories well above 16 MiB; default `max-git-pack-size` is 256 MiB).
- **Git Smart-HTTP & Access Policies:** Native `git clone` and `git push` at `/git/{rid}.git` (and `/git/peers/{peerId}/{rid}.git` for replicated peer namespaces) with fast-forward protection (`allowForcePush` toggle) and owner/collaborator/admin authorization.
- **Pull Requests & Bare-Repo Merge Engine:** Create local or cross-peer PRs (`sourcePeerId`), inspect commits ahead and unified diffs, post comments, and merge directly on bare repositories using `MERGE_COMMIT`, `FAST_FORWARD`, or `SQUASH`.
- **Web UI, CLI, Desktop App & Auth:** Stateless JWT authentication for REST APIs (`/api/v1/**`), HTTP Basic Auth (password or JWT) for `git push`, Picocli CLI, React + TypeScript web application, and a zero-install Electron Desktop App (`desktop/`) using an embedded H2 database (`desktop` Spring profile) with zero Docker/PostgreSQL/Java prerequisites.

---

## Prerequisites

- **Go** 1.26+
- **Java** 17+
- **Maven** 3.9+
- **Node.js** 18+ & **npm** (for `frontend/`)
- **Docker** (for PostgreSQL 16 and Testcontainers)
- **Git** CLI

---

## Desktop App Quickstart (Zero-Install)

Run the packaged standalone Windows executable (`desktop/release/PeerForge 0.1.0.exe`) with **zero external PostgreSQL, Docker, Java, or Go prerequisites**:

1. Launch `PeerForge 0.1.0.exe` (or `desktop/release/win-unpacked/PeerForge.exe`).
2. Optional: open **Settings** to set a Bootstrap Multiaddr, NAT/Relay/DHT options, ports, or `dataDir` (defaults to `~/.peerforge`).
3. Click **Start Node** — PeerForge starts the bundled `p2p-node` and Spring Boot backend (`desktop` profile with file-backed H2) and embeds the web UI directly inside the window.

To build and package the Desktop App from source:
```bash
cd desktop
npm install
npm run prepare:resources
npm run package:win
```
This produces `desktop/release/PeerForge 0.1.0.exe`.

---

## Quickstart (Local Single Node — Dev Mode)

1. **Start PostgreSQL:**
   ```bash
   docker run -d --name peerforge-pg \
     -e POSTGRES_DB=peerforge \
     -e POSTGRES_USER=peerforge \
     -e POSTGRES_PASSWORD=peerforge \
     -p 5432:5432 postgres:16-alpine
   ```

2. **Start `p2p-node`:**
   ```bash
   cd p2p-node
   go run ./cmd/node --key-path ./node.key --listen /ip4/127.0.0.1/tcp/4001 --dht-mode server --grpc-addr 127.0.0.1:9090 --git-backend-addr 127.0.0.1:9091
   ```

3. **Start `backend` (with P2P enabled):**
   - **Bash/Zsh:**
     ```bash
     cd backend
     PEERFORGE_P2P_ENABLED=true mvn spring-boot:run
     ```
   - **PowerShell:**
     ```powershell
     cd backend
     $env:PEERFORGE_P2P_ENABLED="true"; mvn spring-boot:run
     ```

4. **Start `frontend`:**
   ```bash
   cd frontend
   npm install
   npm run dev
   ```
   Open `http://localhost:5173`, register an account, create a repository, and push/browse/merge via Git and the UI.

5. **Optional — Build & run `cli`:**
   ```bash
   cd cli
   mvn -DskipTests package
   java -jar target/peerforge-cli.jar --help
   ```

For multi-node setups across NAT/Wi-Fi networks, cross-peer Pull Requests, and complete flag/API/CLI references, see **[docs/GUIDE.md](docs/GUIDE.md)**.

---

## Running All Tests

```bash
# Go p2p-node
cd p2p-node && go test -count=1 ./...

# Java backend
cd backend && mvn test

# Java CLI
cd cli && mvn test

# React frontend (Vitest + TypeScript/Vite build)
cd frontend && npm test && npm run build

# Electron desktop (Vitest + coverage + TypeScript build)
cd desktop && npm test && npm run build
```

*(On memory-constrained Windows hosts, run suites sequentially with `mvn test -DargLine=-Xmx512m` in `backend/`, `mvn test -DargLine=-Xmx256m` in `cli/`, and `go test -p 1 -count=1 ./...` in `p2p-node/`.)*

---

## Current Limitations

- **Loopback Plaintext gRPC:** The local `backend/` ↔ `p2p-node/` gRPC bridge (`127.0.0.1:9090` and `127.0.0.1:9091`) uses plaintext transport and must remain bound to loopback.
- **Public Read-Only Smart-HTTP Clone:** `/git/**` endpoints permit unauthenticated read-only `git clone` / `fetch`, while `git push` (`git-receive-pack`) enforces HTTP Basic Auth and owner/collaborator/admin authorization.
- **Minimal Unified Diff Viewer:** The web UI renders unified diffs in plain `<pre><code>` blocks without syntax highlighting or inline line-by-line review comments.
- **No Real-Time UI Push:** P2P status, PR lists, and comments refresh on user actions or tab switches rather than via WebSockets or background polling.
