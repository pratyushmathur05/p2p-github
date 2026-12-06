# PeerForge Complete How-To & Reference Guide

This guide covers step-by-step setup and collaboration workflows (Part A) followed by complete references for `p2p-node`, P2P protocols, `peerforge-cli.jar`, Backend REST / Git Smart-HTTP APIs, and Frontend UI routes (Part B).

---

## Part A — Step-by-Step How-To Guides

### 1. Local Single-Node Setup

1. **Start PostgreSQL 16 (Docker):**
   ```bash
   docker run -d --name peerforge-pg \
     -e POSTGRES_DB=peerforge \
     -e POSTGRES_USER=peerforge \
     -e POSTGRES_PASSWORD=peerforge \
     -p 5432:5432 postgres:16-alpine
   ```
2. **Start Go `p2p-node`:**
   ```bash
   cd p2p-node
   go run ./cmd/node \
     --key-path ./node.key \
     --listen /ip4/127.0.0.1/tcp/4001 \
     --dht-mode server \
     --grpc-addr 127.0.0.1:9090 \
     --git-backend-addr 127.0.0.1:9091
   ```
3. **Start Java `backend`:**
   - **Bash/Zsh:**
     ```bash
     cd backend
     PEERFORGE_P2P_ENABLED=true mvn spring-boot:run
     ```
   - **PowerShell:**
     ```powershell
     cd backend
     $env:PEERFORGE_P2P_ENABLED="true"
     mvn spring-boot:run
     ```
   Default backend port is `8080`, repositories are stored in `${user.home}/.peerforge/repositories` (override with `PEERFORGE_REPOS_DIR`), and Flyway applies migrations `V1`–`V6` automatically on startup.
4. **Start React `frontend`:**
   ```bash
   cd frontend
   npm install
   npm run dev
   ```
   Open `http://localhost:5173`. Override the backend URL with `VITE_API_BASE_URL` if the backend is not on `http://localhost:8080`.

---

### 2. Connecting Two Devices on Different Networks

#### Option 1: Public Seed / Relay Node + Two NATed Home-Wi-Fi Peers

1. **Run a public Seed / Relay node** on a host with a reachable public IP (open TCP `4001`):
   ```bash
   cd p2p-node
   go run ./cmd/node \
     --key-path ./relay.key \
     --listen /ip4/0.0.0.0/tcp/4001 \
     --dht-mode server \
     --reachability public \
     --enable-relay-service \
     --git-backend-addr ""
   ```
   Note the printed multiaddress, e.g. `/ip4/<PUBLIC_IP>/tcp/4001/p2p/<RELAY_PEER_ID>`.

2. **Start Peer A** (behind home NAT/Wi-Fi):
   ```bash
   cd p2p-node
   go run ./cmd/node \
     --key-path ./peer-a.key \
     --listen /ip4/0.0.0.0/tcp/4001 \
     --bootstrap /ip4/<PUBLIC_IP>/tcp/4001/p2p/<RELAY_PEER_ID> \
     --enable-auto-relay \
     --enable-hole-punching \
     --grpc-addr 127.0.0.1:9090 \
     --git-backend-addr 127.0.0.1:9091
   ```

3. **Start Peer B** (on another NATed network):
   ```bash
   cd p2p-node
   go run ./cmd/node \
     --key-path ./peer-b.key \
     --listen /ip4/0.0.0.0/tcp/4001 \
     --bootstrap /ip4/<PUBLIC_IP>/tcp/4001/p2p/<RELAY_PEER_ID> \
     --enable-auto-relay \
     --enable-hole-punching \
     --grpc-addr 127.0.0.1:9090 \
     --git-backend-addr 127.0.0.1:9091
   ```
   Each peer connects to the relay, advertises on `/peerforge/v1/peers`, obtains `/p2p-circuit` addresses via AutoRelay, and attempts direct NAT traversal via DCUtR hole-punching.

#### Option 2: Tailscale / ZeroTier Mesh VPN
If both devices share a Tailscale or ZeroTier virtual LAN, no public relay is needed. Start Peer A with `--listen /ip4/<TAILSCALE_IP_A>/tcp/4001 --dht-mode server`, and start Peer B with `--bootstrap /ip4/<TAILSCALE_IP_A>/tcp/4001/p2p/<PEER_A_ID>`.

---

### 3. Authentication & CLI Setup

1. **Build the CLI:**
   ```bash
   cd cli
   mvn -DskipTests package
   ```
2. **Register & Login:**
   ```bash
   java -jar cli/target/peerforge-cli.jar auth register -u alice -p alicePass123
   java -jar cli/target/peerforge-cli.jar auth login -u alice -p alicePass123
   ```
3. **Export the JWT token** printed by `auth login`:
   - **PowerShell:** `$env:PEERFORGE_TOKEN="<JWT_TOKEN>"`
   - **Bash/Zsh:** `export PEERFORGE_TOKEN="<JWT_TOKEN>"`
   *(Alternatively pass `--token <JWT_TOKEN>` or `--api-url <URL>` to any CLI command.)*
4. **Authenticating `git push`:**
   Git Smart-HTTP `git-receive-pack` uses HTTP Basic Auth (`GitBasicAuthFilter`). When `git push` prompts for credentials, enter your PeerForge username and either:
   - Your account **password**, or
   - Your **JWT token** as the password.

---

### 4. Creating, Cloning, and Pushing a Repository

1. **Create a repository** in the Web UI (`/` -> **Create Repository**, which auto-fills `creatorPeerId` from `/api/v1/p2p/status`) or via CLI:
   ```bash
   java -jar cli/target/peerforge-cli.jar repo create my-repo --description "Sample repo"
   ```
2. **Clone and push via native `git`:**
   ```bash
   git clone http://localhost:8080/git/<RID>.git
   cd <RID>
   git checkout -B main
   echo "# My Repo" > README.md
   git add README.md
   git commit -m "chore: initial commit"
   git push -u origin main
   ```
3. **Fast-Forward Protection & `allowForcePush`:**
   - By default, `allowForcePush` is `false`: non-fast-forward pushes (e.g. `git push --force`) are rejected.
   - The repository owner (or `ROLE_ADMIN`) can toggle `allowForcePush` in the Web UI (**Collaborators & Settings** tab) or via `PATCH /api/v1/repositories/{rid}/settings`.

---

### 5. P2P Collaboration Between Two Peers (Cross-Peer Pull Requests)

1. **Peer A creates, pushes, and announces:**
   - Peer A creates `<RID>`, pushes commits to `main`, and announces (`auto-announce-on-push` is `true` by default, or click **Announce** in the UI / run `repo announce <RID>`).
   - `backend` signs a `sigref` inventory via `p2p-node` and publishes a `RepositoryAnnouncementEvent` on GossipSub (`/peerforge/v1/repositories`).
2. **Peer B replicates Peer A's namespace:**
   - Peer B receives the announcement (or triggers `POST /api/v1/repositories/{rid}/sync` / `repo sync <RID> --peer-id <PEER_A_ID>`).
   - Peer B fetches the packfile + `sigref` over `/peerforge/git/1.0.0`, verifies the Ed25519 signature, and imports Peer A's refs into `refs/namespaces/<PEER_A_ID>/refs/heads/...` in its bare repo.
3. **Peer B clones/pushes their own changes:**
   - Peer B clones Peer A's namespace (`git clone http://localhost:8080/git/peers/<PEER_A_ID>/<RID>.git`), creates a branch (e.g. `feature-b`), commits, pushes to their own node (`http://localhost:8080/git/<RID>.git`), and announces.
4. **Peer A syncs and merges a Cross-Peer Pull Request:**
   - Peer A syncs Peer B's namespace into `refs/namespaces/<PEER_B_ID>/refs/heads/feature-b`.
   - In the Web UI (`/repos/<RID>` -> **Pull Requests** -> **New Pull Request**), Peer A sets:
     - **Source Ref:** `feature-b`
     - **Source Peer ID:** `<PEER_B_ID>`
     - **Target Ref:** `main`
   - Peer A reviews the commits ahead and unified diff, adds comments, selects a merge strategy (`MERGE_COMMIT`, `FAST_FORWARD`, or `SQUASH`), and clicks **Merge Pull Request**.

---

### 6. Shared-Node Collaborators

When multiple users share the same PeerForge backend instance:
- The repository owner (or `ROLE_ADMIN`) opens **Collaborators & Settings** on `/repos/<RID>` (or calls `POST /api/v1/repositories/{rid}/collaborators`) to add a registered username.
- Collaborators can push (`git push`), trigger `/announce` and `/sync`, and merge Pull Requests on that repository.
- Only the repository owner or `ROLE_ADMIN` can add/remove collaborators or change `allowForcePush`.

---

### 7. Using the PeerForge Desktop App

1. **Launch:** Open `PeerForge 0.1.0.exe` (or `desktop/release/win-unpacked/PeerForge.exe`). The window opens in `STOPPED` state showing the **Welcome to PeerForge** card.
2. **Configure Settings (optional):** Click **Settings** in the top bar to adjust:
   - **Bootstrap Multiaddr** (to join a remote relay/seed peer)
   - **Listen Port**, **DHT Mode** (`auto` / `client` / `server`), **Reachability** (`auto` / `public` / `private`), **Enable AutoRelay**, and **Enable Hole-Punching (DCUtR)**
   - **Backend Port**, **gRPC Port**, **Git Backend Port**, and **Data Directory**
3. **Start & Stop Node:** Click **Start Node** to launch the bundled `p2p-node` and Spring Boot backend (`desktop` profile). Once `RUNNING`, the PeerForge web UI loads directly inside the window. Click **Stop Node** (or close the window) to cleanly shut down both processes with zero orphan processes.
4. **View Logs:** Click **Logs** in the top bar to inspect live `[p2p-node]`, `[backend]`, and `[desktop]` runtime output (bounded to the latest 500 lines).
5. **Data Storage:** By default, data is stored under `~/.peerforge`:
   - `~/.peerforge/node.key` — Ed25519 peer identity key
   - `~/.peerforge/data/peerforge.mv.db` — File-backed H2 database (PostgreSQL compatibility mode)
   - `~/.peerforge/repositories/` — Bare Git repositories (`<RID>.git`)
   - Electron user data directory — `desktop-config.json` (saved Desktop App settings)

---

## Part B — Complete Reference

### 1. `p2p-node` CLI Flags & Defaults

Defined in `p2p-node/cmd/node/main.go` and `p2p-node/internal/config/config.go`:

| Flag | Default | Description |
| :--- | :--- | :--- |
| `--key-path` | `~/.peerforge/node.key` (when empty) | Path to the node Ed25519 identity key file |
| `--listen` | `/ip4/127.0.0.1/tcp/0` | Comma-separated libp2p listen multiaddresses |
| `--bootstrap` | `""` | Comma-separated bootstrap peer multiaddresses (`/ip4/.../tcp/.../p2p/<peerID>`) |
| `--dht-mode` | `auto` | Kademlia DHT mode: `auto`, `client`, `server`, or `auto-server` |
| `--rendezvous` | `/peerforge/v1/peers` | Rendezvous discovery namespace |
| `--topic` | `/peerforge/v1/nodes` | GossipSub node announcement topic |
| `--repo-topic` | `/peerforge/v1/repositories` | GossipSub repository announcement topic |
| `--grpc-addr` | `127.0.0.1:9090` | Loopback address for local `P2PNodeService` gRPC bridge |
| `--git-backend-addr` | `127.0.0.1:9091` | Loopback address of Java `GitTransferBackend` gRPC server (empty `""` to disable serving) |
| `--discovery-interval` | `30s` | Rendezvous advertisement and discovery interval |
| `--discovery-timeout` | `15s` | DHT bootstrap and discovery timeout |
| `--announcement-interval` | `60s` | Periodic GossipSub node announcement interval |
| `--shutdown-timeout` | `3s` | Graceful shutdown timeout for goodbye announcement |
| `--connect` | `""` | Optional target peer multiaddress to ping and exit |
| `--dial-timeout` | `10s` | Peer connection dial timeout |
| `--stream-timeout` | `10s` | Ping/pong stream timeout |
| `--max-git-pack-size` | `268435456` (`256 MiB`) | Maximum total Git packfile size in bytes |
| `--max-peers` | `50` | Maximum number of connected libp2p peers |
| `--enable-relay-service` | `false` | Run a Circuit Relay v2 server for NATed peers |
| `--enable-auto-relay` | `true` | Enable AutoRelay to obtain `/p2p-circuit` addresses when behind NAT |
| `--enable-hole-punching` | `true` | Enable DCUtR hole-punching for direct NAT traversal |
| `--relay-peers` | `""` | Comma-separated static relay multiaddresses (defaults to `--bootstrap` peers if empty) |
| `--reachability` | `auto` | AutoNAT reachability mode: `auto`, `public`, or `private` |

---

### 2. P2P Protocols & Cryptographic Formats

- **Kademlia DHT Prefix:** `/peerforge` (isolates `/peerforge/kad/1.0.0`)
- **Rendezvous Namespace:** `/peerforge/v1/peers`
- **GossipSub Topics:** `/peerforge/v1/nodes` (node announcements), `/peerforge/v1/repositories` (repository announcements)
- **Git Packfile Stream Protocol:** `/peerforge/git/1.0.0` (chunked streaming of `sigref_json` + packfile slices)
- **Ping Protocol:** `/peerforge/v1/ping/1.0.0`
- **Loopback gRPC (`proto/peerforge/p2p/v1/p2p.proto`):**
  - `P2PNodeService` (`127.0.0.1:9090`): `GetNodeInfo`, `SignPayload`, `VerifyPayload`, `PublishRepositoryAnnouncement`, `StreamRepositoryAnnouncements`, `FetchGitPack`
  - `GitTransferBackend` (`127.0.0.1:9091`): `ServeGitPack`
- **Deterministic Repository ID (RID):** 64 lowercase hex characters (`SHA-256` over `"peerforge:repo-id:v1\0"` + RFC 8785 JCS-canonicalized identity document JSON).
- **Signed Reference Inventory (`sigref`):** JSON object (`version`, `rid`, `peerId`, `timestamp`, `nonce`, `refs`) canonicalized via RFC 8785 JCS and signed with the node's Ed25519 key over `"peerforge:sigref:v1\0"` + canonical bytes.

---

### 3. Picocli CLI (`peerforge-cli.jar`) Reference

Global options (inherited by all subcommands):
- `--api-url <url>` — Backend base URL (default: `PEERFORGE_API_URL` or `http://localhost:8080`)
- `--token <jwt>` — JWT Bearer token (default: `PEERFORGE_TOKEN`)
- `--json` — Print raw JSON output
- `-h, --help` / `-V, --version`

Commands:
- `auth register -u <username> -p <password>` — Register a new user account
- `auth login -u <username> -p <password>` — Authenticate and print a JWT Bearer token
- `p2p status` — Show local Peer ID, listen addresses, and connected peers
- `repo create <name> [--description <desc>] [--creator-peer-id <peerId>] [--nonce <nonce>]` — Create repository (`--creator-peer-id` auto-detected from `/api/v1/p2p/status` if omitted)
- `repo list` — List all repositories
- `repo get <rid>` — Show repository metadata and Smart-HTTP clone URL
- `repo refs <rid> [--peer-id <peerId>]` — List Git references (optionally filtered by peer)
- `repo announce <rid>` — Sign `sigref` and publish repository announcement over GossipSub
- `repo sync <rid> [--peer-id <peerId>]` — Synchronize repository objects and refs from connected or specified peer

---

### 4. Backend REST & Git Smart-HTTP API Reference

All `/api/v1/**` endpoints require `Authorization: Bearer <jwt>` **except** `POST /api/v1/auth/register` and `POST /api/v1/auth/login`.

#### Auth (`/api/v1/auth`)
- `POST /api/v1/auth/register` — Body: `{ username, password }` -> `201 Created` (`UserProfileResponse`)
- `POST /api/v1/auth/login` — Body: `{ username, password }` -> `200 OK` (`AuthTokenResponse` with JWT)
- `GET /api/v1/auth/me` — Returns current `UserProfileResponse` (`username`, `role`, `createdAt`)

#### P2P Status (`/api/v1/p2p`)
- `GET /api/v1/p2p/status` — Returns `{ peerId, listenAddrs, connectedPeers }`

#### Repositories (`/api/v1/repositories`)
- `POST /api/v1/repositories` — Body: `{ name, description?, creatorPeerId, nonce? }` -> `201 Created` (`RepositoryResponse`)
- `GET /api/v1/repositories` — List all repositories
- `GET /api/v1/repositories/{rid}` — Get repository metadata
- `GET /api/v1/repositories/{rid}/refs?peerId=...` — List refs (optional `peerId` filter)
- `POST /api/v1/repositories/{rid}/announce` — Sign `sigref` & announce on GossipSub (owner/collaborator/admin)
- `POST /api/v1/repositories/{rid}/sync?peerId=...` — Replicate from all connected peers or specific `peerId` (owner/collaborator/admin)

#### Code Browsing & Peers (`/api/v1/repositories/{rid}`)
- `GET /api/v1/repositories/{rid}/commits?ref=...&peerId=...&limit=20&offset=0` — Paginated commit history
- `GET /api/v1/repositories/{rid}/tree?ref=...&peerId=...&path=...` — Directory entries (`TREE` / `BLOB`)
- `GET /api/v1/repositories/{rid}/blob?ref=...&peerId=...&path=...` — File content (`binary`, `truncated`, `content`)
- `GET /api/v1/repositories/{rid}/peers` — Known peers (`peerId`, `refsDigest`, `lastSigrefTimestamp`, `lastSyncedAt`, `hasLocalNamespace`)

#### Collaborators & Settings (`/api/v1/repositories/{rid}`)
- `GET /api/v1/repositories/{rid}/collaborators` — List collaborators
- `POST /api/v1/repositories/{rid}/collaborators` — Body: `{ username }` -> `201 Created` (owner/admin only)
- `DELETE /api/v1/repositories/{rid}/collaborators/{username}` -> `204 No Content` (owner/admin only)
- `PATCH /api/v1/repositories/{rid}/settings` — Body: `{ allowForcePush }` (owner/admin only)

#### Pull Requests & Comments (`/api/v1/repositories/{rid}/pulls`)
- `POST /api/v1/repositories/{rid}/pulls` — Body: `{ title, description?, sourceRef, sourcePeerId?, targetRef }` -> `201 Created`
- `GET /api/v1/repositories/{rid}/pulls?status=OPEN|MERGED|CLOSED` — List PRs (optional `status` filter)
- `GET /api/v1/repositories/{rid}/pulls/{prNumber}` — Get PR details
- `GET /api/v1/repositories/{rid}/pulls/{prNumber}/diff` — Get merge-base, commits ahead, and unified file diffs
- `POST /api/v1/repositories/{rid}/pulls/{prNumber}/merge` — Optional body: `{ strategy: "MERGE_COMMIT" | "FAST_FORWARD" | "SQUASH" }` (defaults to `MERGE_COMMIT`; requires owner/collaborator/admin)
- `POST /api/v1/repositories/{rid}/pulls/{prNumber}/close` — Close PR (PR author, repo owner, or admin)
- `GET /api/v1/repositories/{rid}/pulls/{prNumber}/comments` — List PR comments
- `POST /api/v1/repositories/{rid}/pulls/{prNumber}/comments` — Body: `{ body }` -> `201 Created`

#### Git Smart-HTTP (`/git/**`)
- `GET /git/{rid}.git/info/refs?service=...&peerId=...` — Ref advertisement (public read)
- `GET /git/peers/{peerId}/{rid}.git/info/refs?service=...` — Peer-namespaced ref advertisement (public read)
- `POST /git/{rid}.git/git-upload-pack?peerId=...` — Git clone/fetch packfile (public read)
- `POST /git/peers/{peerId}/{rid}.git/git-upload-pack` — Peer-namespaced clone/fetch (public read)
- `POST /git/{rid}.git/git-receive-pack` — Git push (requires HTTP Basic Auth + owner/collaborator/admin; enforces `allowForcePush`)

---

### 5. Frontend Routes & Tabs Reference

| Route | Auth | Purpose |
| :--- | :--- | :--- |
| `/login` | Public | User login form (`POST /api/v1/auth/login`) |
| `/register` | Public | User registration form (`POST /api/v1/auth/register`) |
| `/` | Protected | Repositories Dashboard (search filter + Create Repository form with `creatorPeerId` auto-fill) |
| `/p2p` | Protected | P2P Network Status (`peerId`, `listenAddrs`, `connectedPeers`, Refresh) |
| `/repos/:rid` | Protected | Repository Detail page with header controls (Peer selector, Ref selector, Clone URL copy, Announce, Sync) and 5 tabs: **Code**, **Commits**, **Pull Requests**, **Peers**, **Collaborators & Settings** |

---

### 6. Desktop App Configuration & Packaging Reference

#### `desktop-config.json` Fields & Defaults
Managed by `desktop/src/main/configStore.ts`:

| Field | Default | Description |
| :--- | :--- | :--- |
| `bootstrapMultiaddr` | `""` | Optional bootstrap peer multiaddress passed via `--bootstrap` |
| `listenPort` | `4001` | libp2p TCP listen port (`/ip4/0.0.0.0/tcp/<listenPort>`) |
| `dhtMode` | `auto` | Kademlia DHT mode (`auto`, `client`, or `server`) |
| `enableAutoRelay` | `true` | Enable AutoRelay (`/p2p-circuit`) |
| `enableHolePunching` | `true` | Enable DCUtR NAT hole-punching |
| `reachability` | `auto` | AutoNAT reachability (`auto`, `public`, or `private`) |
| `backendPort` | `8080` | Spring Boot HTTP port (`--server.port`) |
| `grpcPort` | `9090` | Loopback `P2PNodeService` gRPC port |
| `gitBackendPort` | `9091` | Loopback `GitTransferBackend` gRPC port |
| `dataDir` | `~/.peerforge` | Root directory for `node.key`, `data/`, and `repositories/` |

#### `application-desktop.yml` Properties
Used when `backend` runs with `--spring.profiles.active=desktop`:
- `spring.datasource.url`: `jdbc:h2:file:${peerforge.desktop.data-dir:${user.home}/.peerforge/data}/peerforge;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH`
- `peerforge.desktop.ui-enabled`: `true` (enables static UI serving, SPA fallback, and `<iframe>` embedding for the Desktop App; `false` in default profile)
- `peerforge.desktop.ui-dir`: `${PEERFORGE_DESKTOP_UI_DIR:../frontend/dist}`

#### Desktop Packaging Scripts (`desktop/package.json`)
- `npm run prepare:resources` (`desktop/scripts/prepare-resources.mjs`): Builds `p2p-node.exe` (`go build`), `peerforge-backend.jar` (`mvn -DskipTests package`), `frontend-dist/` (`npm run build`), and a stripped JDK 17 `jlink` runtime (`resources-stage/jre`) into `desktop/resources-stage/`.
- `npm run package:win`: Compiles TypeScript (`tsc`) and runs `electron-builder --win portable` to produce `desktop/release/PeerForge 0.1.0.exe`.
