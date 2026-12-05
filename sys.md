# PeerForge — System Design

**Version:** 1.0  
**Architecture:** Hybrid, Local-First, Peer-to-Peer  
**Backend:** Java + Spring Boot  
**Networking:** Go + libp2p  
**Version Control:** Native Git  
**Database:** PostgreSQL

---

## 1. Project Overview

PeerForge is a decentralized Git hosting and collaboration platform inspired by GitHub and Radicle.

It allows developers to create repositories, push and pull code, collaborate through issues and pull requests, and distribute repositories through a peer-to-peer network.

Unlike conventional Git hosting platforms, PeerForge does not require a centralized server to store or distribute source code.

### Core objectives

1. Provide a familiar GitHub-like web experience.
2. Support standard Git workflows through a CLI.
3. Allow repositories to be replicated between independent peers.
4. Verify repository ownership and updates using cryptographic signatures.
5. Maintain repository availability through distributed replication.
6. Support local-first workflows, including offline development.

### Architecture principles

- Git is the source of truth for version-controlled content.
- Every P2P node owns its cryptographic identity.
- Repository discovery and data transfer are separate operations.
- Peers exchange repository updates through gossip.
- Git handles actual object transfer.
- The central server provides convenience, not control over repository content.
- All received repository data must be independently verified.

---

## 2. System Architecture

PeerForge consists of four primary components.

### A. Web Application

**Technology:** Next.js, React, TypeScript, Tailwind CSS.

Responsibilities:
- User dashboard.
- Developer profiles.
- Repository browsing.
- Commit and branch history.
- Issues and pull requests.
- Repository permissions.
- Peer availability dashboard.
- Replication status.

### B. Control Plane

**Technology:** Java, Spring Boot, Spring Security, PostgreSQL.

Responsibilities:
- User registration and authentication.
- User-to-peer identity association.
- Repository metadata.
- Repository membership and permissions.
- Issue and pull-request metadata for the initial release.
- Bootstrap peer discovery.
- Web application APIs.
- Audit logging.

The control plane must not be the only source of repository data.

### C. P2P Node

**Technology:** Go, libp2p.

Responsibilities:
- Generate and manage peer identities.
- Maintain peer connections.
- Discover other peers.
- Exchange signed repository announcements.
- Subscribe to repository update events.
- Replicate Git repositories.
- Validate peer identities and signed updates.
- Maintain local repository storage.
- Handle interrupted transfers and reconnections.

Every user running PeerForge should be able to run their own node.

### D. Git Storage Engine

**Technology:** Native Git.

Responsibilities:
- Initialize bare repositories.
- Store commits, trees and blobs.
- Manage Git references.
- Generate and consume packfiles.
- Perform fetch and push operations.
- Maintain peer-specific namespaces.

Git repositories should be stored on the local filesystem, not in PostgreSQL.

---

## 3. High-Level Component Flow

```text
                 WEB CLIENT
                     |
                     v
              SPRING BOOT API
                     |
           +---------+---------+
           |                   |
           v                   v
       POSTGRESQL          LOCAL NODE
       Metadata                |
                               v
                         LIBP2P NETWORK
                               |
                 +-------------+-------------+
                 |             |             |
                 v             v             v
              PEER A        PEER B        PEER C
                 |             |             |
                 +-------------+-------------+
                               |
                         GIT REPLICATION
                               |
                         LOCAL GIT DATA
```

The control plane and data plane are independent.

A user should be able to clone a public repository from an available peer even if the central metadata API is temporarily unavailable, provided the repository identity and peer information are already known.

---

## 4. Technology Decisions

| Component | Technology |
|---|---|
| Frontend | Next.js + TypeScript |
| Backend | Java + Spring Boot |
| Authentication | Spring Security + JWT |
| Database | PostgreSQL |
| P2P networking | Go + libp2p |
| Peer discovery | Kademlia DHT |
| Update notifications | GossipSub |
| Data transfer | Git fetch/pack protocol |
| Identity | Ed25519 |
| Communication | gRPC + Protobuf |
| Version control | Native Git |
| CLI | Go + Cobra |
| Deployment | Docker + Linux |
| CI/CD | Jenkins |

---

## 5. Repository Identity

Every repository must have a stable identity independent of its owner's username or hosting location.

Each repository has:

- A unique repository identifier (RID).
- An identity document.
- One or more authorized delegates.
- A signature threshold.
- A default branch.
- A visibility policy.
- Repository metadata.

The RID should be derived from a canonical representation of the initial identity document.

Example:

```json
{
  "version": 1,
  "name": "peerforge-demo",
  "description": "Decentralized Git repository",
  "defaultBranch": "main",
  "visibility": "public",
  "delegates": [
    "did:key:OWNER_PUBLIC_ID"
  ],
  "threshold": 1
}
```

The identity document establishes the repository's initial trust configuration.

For the MVP, use one owner and a signature threshold of one. Multiple delegates and threshold authorization can be implemented later.

---

## 6. Peer Identity

Every node generates its own Ed25519 key pair.

```text
Peer Identity
    |
    +-- Private key
    |      Stored locally
    |
    +-- Public key
           |
           +-- Peer ID
           +-- Digital signature verification
```

Requirements:

- Generate identities locally.
- Never transmit private keys.
- Persist keys securely.
- Sign repository announcements.
- Sign peer-owned reference updates.
- Verify signatures before accepting updates.

A PeerForge web account and a P2P identity are different entities.

The user may associate one or more peer identities with their account by signing a challenge with the corresponding private key.

---

## 7. Repository Storage

Each node maintains bare Git repositories.

Suggested structure:

```text
~/.peerforge/
│
├── identity/
│   └── node.key
│
├── repositories/
│   └── <RID>/
│       ├── objects/
│       ├── refs/
│       └── config
│
├── cache/
├── logs/
└── config/
    └── node.yaml
```

Peer-specific references should use Git namespaces.

Conceptually:

```text
refs/namespaces/<PEER_ID>/refs/heads/main
refs/namespaces/<PEER_ID>/refs/heads/dev
refs/namespaces/<PEER_ID>/refs/tags/v1.0
```

This allows multiple peers to maintain independent branch references while sharing a Git object database.

A peer must not silently overwrite another peer's references.

---

## 8. Repository Collaboration

PeerForge will implement collaboration inspired by Radicle's Collaborative Objects (COBs).

Long-term, issues and pull requests should be represented as signed Git objects organized into commit DAGs.

Initial object types:

- Repository identity.
- Issue.
- Patch (pull request).
- Review.
- Comment.

Each object should have:

- A unique identifier.
- An author identity.
- A timestamp.
- A parent or causal reference.
- A signed payload.
- A repository association.

Concurrent updates should be non-destructive.

For example, two comments submitted offline should both survive synchronization.

For the first release, the web application may maintain issue and PR metadata in PostgreSQL. Moving these objects into Git is a later decentralization milestone.

---

## 9. Hybrid Control Plane

Centralized responsibilities:

- Accounts.
- Web sessions.
- Repository discovery index.
- Usernames and profiles.
- Initial repository metadata.
- Issue and PR web interface.
- Bootstrap peer information.

Decentralized responsibilities:

- Repository content.
- Git objects.
- Peer-owned branches.
- Repository announcements.
- Signed updates.
- Repository replication.

The central service may maintain a cache of peer availability, but that cache is not authoritative.

If the service goes offline, existing peers should still be able to communicate and replicate repositories.

---

## 10. Backend Modules

```text
backend/
├── auth/
├── users/
├── repositories/
├── identity/
├── permissions/
├── peers/
├── git/
├── collaboration/
│   ├── issues/
│   ├── patches/
│   └── reviews/
├── events/
└── common/
```

Use a modular monolith rather than microservices initially.

---

## 11. Database Design

Core tables:

| Table | Responsibility |
|---|---|
| users | Web accounts |
| user_peer_identities | Associated P2P identities |
| repositories | Repository metadata and RID |
| repository_delegates | Authorized repository delegates |
| repository_members | User permissions |
| peers | Known P2P nodes |
| repository_peers | Repository-to-peer relationships |
| repository_events | Audit events |
| issues | Issue metadata |
| issue_comments | Issue discussions |
| pull_requests | Patch/PR metadata |
| pull_request_reviews | Review records |
| stars | Repository stars |
| forks | Fork relationships |

Important design rules:

1. Use UUIDs for internal database primary keys.
2. Use a separate cryptographic RID for repository identity.
3. Never store peer private keys in PostgreSQL.
4. Store timestamps in UTC.
5. Use foreign keys and appropriate indexes.
6. Treat peer availability as temporary information.
7. Keep Git object data outside the relational database.

---

## 12. API Design

Base URL: `/api/v1`

Authentication:

```text
POST /auth/register
POST /auth/login
POST /auth/refresh
```

Repositories:

```text
POST   /repos
GET    /repos/{owner}/{name}
GET    /repos/{rid}
DELETE /repos/{rid}
GET    /repos/{rid}/branches
GET    /repos/{rid}/commits
GET    /repos/{rid}/peers
POST   /repos/{rid}/fork
```

Peer management:

```text
POST /peers/register
GET  /peers/{peerId}
GET  /peers/{peerId}/status
POST /repos/{rid}/announce
GET  /repos/{rid}/replication
```

Collaboration:

```text
GET  /repos/{rid}/issues
POST /repos/{rid}/issues
GET  /repos/{rid}/pulls
POST /repos/{rid}/pulls
POST /repos/{rid}/pulls/{id}/reviews
```

Git smart HTTP endpoints may also be provided for compatibility with ordinary Git clients.

The P2P daemon should use gRPC to communicate with the local backend integration.

---

## 13. Security Requirements

- Ed25519 identity keys.
- Signed repository announcements.
- Signed reference updates.
- Authenticated and encrypted peer connections.
- Repository-level RBAC.
- Rate limits and connection limits.
- Git object validation.
- Anti-replay protection.
- Force-push restrictions.
- Secure private-key storage.
- No automatic execution of received Git hooks.
- Strict isolation of untrusted repository content.

Public repositories are the first release target.

Private repository encryption and secure key distribution are deferred until the public replication protocol is stable.

---

## 14. Deployment Architecture

Development environment:

```text
Docker Compose
│
├── frontend
├── backend
├── postgres
├── peer-node-a
└── peer-node-b
```

Production:

```text
Web frontend
    |
API server
    |
PostgreSQL

Independent P2P nodes
    |
Bootstrap / discovery service
    |
Public peers and seed nodes
```

The bootstrap service should help new nodes discover the network. It should not become a mandatory data-transfer server.

---

## 15. Non-Functional Requirements

- Repository data must survive central API downtime.
- Replication must be retryable and idempotent.
- Peers must be independently authenticated.
- Repository data must be integrity-checked.
- Network interruptions must not corrupt repository state.
- Nodes must support protocol version negotiation.
- Repository synchronization must not overwrite unrelated peer namespaces.
- The application must expose useful node and replication metrics.

---

## 16. Out of Scope for Version 1

- Blockchain.
- Cryptocurrency.
- Token-based hosting rewards.
- Fully decentralized usernames.
- Private repository encryption.
- Distributed CI/CD execution.
- AI code review.
- Complex multi-delegate governance.
- Full Radicle COB compatibility.

These are future extensions, not MVP requirements.

---

## 17. Primary Success Criteria

PeerForge v1 is successful when:

1. Users can register and create repositories.
2. Standard Git clone, push and pull work.
3. Independent P2P nodes can discover each other.
4. Public repositories can be replicated without central source-code storage.
5. A repository remains available when its original creator goes offline, provided another peer seeds it.
6. Invalid signatures and unauthorized updates are rejected.
7. The CLI can manage nodes and repositories.
8. The web interface can display repository and peer information.

**Primary architectural objective: centralized convenience, decentralized ownership and replication.**