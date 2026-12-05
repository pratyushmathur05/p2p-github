# PeerForge

PeerForge is a hybrid, local-first, decentralized Git hosting and collaboration platform combining a Go/libp2p peer-to-peer networking engine with a Java/Spring Boot Git storage and metadata backend.

## Architecture

```text
+-------------------------------------------------------------------+
|                        PeerForge Node Host                        |
|                                                                   |
|  +---------------------------+     gRPC (127.0.0.1)    +--------+ |
|  |   backend/ (Java 17)      | <=====================> |        | |
|  | - Spring Boot 3 REST API  |   P2PNodeService (9090) | p2p-   | |
|  | - PostgreSQL + Flyway     |   GitTransferBackend    | node/  | |
|  | - RFC 8785 RID & sigrefs  |          (9091)         | (Go)   | |
|  | - JGit bare repos & packs |                         |        | |
|  +---------------------------+                         +---+----+ |
+------------------------------------------------------------|------+
                                                             |
                   libp2p (TLS/Noise, Kademlia DHT,          |
                   Rendezvous, GossipSub, /peerforge/git/1.0.0)
                                                             v
                                                       Remote Peers
```

- **`proto/peerforge/p2p/v1/p2p.proto`**: Shared Protocol Buffers / gRPC contract between `p2p-node/` and `backend/`.
- **`p2p-node/`** (Go + `go-libp2p v0.52.0`): Ed25519 node identity, Kademlia DHT (`/peerforge`), rendezvous peer discovery (`/peerforge/v1/peers`), signed GossipSub announcements (`/peerforge/v1/nodes` and `/peerforge/v1/repositories`), `/peerforge/git/1.0.0` byte-stream relay, and loopback-only gRPC bridge (`127.0.0.1`).
- **`backend/`** (Java 17 + Spring Boot 3 + PostgreSQL + Flyway + JGit): RFC 8785 deterministic Repository IDs (RIDs), bare Git storage (`<repositories-dir>/<RID>.git`), peer-namespaced refs (`refs/namespaces/<peerId>/...`), signed reference inventories (`sigrefs`), JGit packfile export/import, and `/api/v1/repositories` + `/api/v1/p2p/status` REST APIs.

## Prerequisites

- **Go** 1.26+
- **Java** 17+
- **Maven** 3.9+
- **Docker** (required for PostgreSQL / Testcontainers integration tests)

## Running Tests

### Go (`p2p-node/`)
```bash
cd p2p-node
go test -count=1 ./...
```

### Java (`backend/`)
```bash
cd backend
mvn test
```

## Running Locally (2-Node Demo)

1. Start **Node A** (bootstrap / DHT server):
   ```bash
   cd p2p-node
   go run ./cmd/node --key-path ./node-a.key --listen /ip4/127.0.0.1/tcp/4001 --dht-mode server --grpc-addr 127.0.0.1:9090 --git-backend-addr 127.0.0.1:9091
   ```
   Copy the `/ip4/127.0.0.1/tcp/4001/p2p/<PEER_A_ID>` address printed under `Listening on:`.

2. Start **Node B** in a second terminal:
   ```bash
   cd p2p-node
   go run ./cmd/node --key-path ./node-b.key --listen /ip4/127.0.0.1/tcp/4002 --dht-mode server --bootstrap /ip4/127.0.0.1/tcp/4001/p2p/<PEER_A_ID> --grpc-addr 127.0.0.1:9092 --git-backend-addr 127.0.0.1:9093
   ```

3. Start the Java backend (with PostgreSQL running and `PEERFORGE_P2P_ENABLED=true`):
   ```bash
   cd backend
   PEERFORGE_P2P_ENABLED=true mvn spring-boot:run
   ```
   Verify connectivity via `GET http://localhost:8080/api/v1/p2p/status`, create repositories via `POST /api/v1/repositories`, announce via `POST /api/v1/repositories/{rid}/announce`, and sync via `POST /api/v1/repositories/{rid}/sync`.

## Current Limitations

- Local Java–Go gRPC bridge uses plaintext strictly on loopback (`127.0.0.1`).
- `/peerforge/git/1.0.0` packfile transfer uses a 16 MiB single-frame limit (chunked streaming is planned for larger repositories).
- User authentication, Spring Security, and repository RBAC are not yet implemented.
