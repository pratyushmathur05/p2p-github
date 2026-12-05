# PeerForge — P2P Protocol Specification

**Version:** 0.1 — Initial MVP specification  
**Transport:** libp2p  
**Language:** Go  
**Version Control:** Git  
**Identity:** Ed25519  
**Discovery:** Kademlia DHT + GossipSub

---

## 1. Protocol Overview

PeerForge uses a peer-to-peer architecture in which each node can act as both a client and a server.

Nodes communicate to:

1. Discover other nodes.
2. Discover repositories.
3. Announce repository updates.
4. Exchange repository metadata.
5. Replicate Git objects.
6. Verify repository authenticity.

The protocol separates discovery from data transfer.

**Gossip is used for metadata and update notifications. Git is used for repository data transfer.**

This follows one of Radicle's most important architectural principles.

---

## 2. Node Identity

Every PeerForge node must have a cryptographic identity.

### Key generation

Each node generates an Ed25519 key pair.

```text
Private Key
    |
    +----> Stored locally
    |
Public Key
    |
    +----> Peer ID
```

The Peer ID is derived from the public key using a deterministic encoding.

The private key must never leave the node.

### Node identity structure

```json
{
  "peer_id": "peerforge:<PUBLIC_KEY_ID>",
  "public_key": "<ED25519_PUBLIC_KEY>",
  "protocol_version": 1,
  "created_at": 1790000000
}
``` 

A node can optionally associate a human-readable alias with its identity.

An alias is not an authentication mechanism.

### Identity verification

When Node A receives a signed message from Node B:

1. Extract Node B's public key.
2. Derive the expected Peer ID.
3. Compare it with the claimed Peer ID.
4. Verify the message signature.
5. Check message timestamp and replay protection.

Reject messages with invalid identities or signatures.

---

## 3. Repository Identity

Every repository has a stable RID.

The RID is derived from the canonical repository identity document.

Example:

```json
{
  "version": 1,
  "name": "demo-project",
  "description": "PeerForge demonstration repository",
  "default_branch": "main",
  "visibility": "public",
  "delegates": [
    "peerforge:OWNER_PUBLIC_KEY"
  ],
  "threshold": 1
}
```

The identity document establishes:

- Repository ownership.
- Authorized delegates.
- Signature threshold.
- Default branch.
- Repository visibility.
- Repository metadata.

The canonical representation must be deterministic before hashing.

Use a well-defined canonical JSON implementation rather than relying on arbitrary JSON serialization.

For the MVP, one delegate and a threshold of one are sufficient.

---

## 4. Network Architecture

The network consists of three types of nodes.

### A. Regular Peer

A regular peer:
- Runs the PeerForge daemon.
- Hosts repositories selected by the user.
- Discovers other peers.
- Exchanges repository data.
- Announces updates.

### B. Bootstrap Peer

A bootstrap peer:
- Helps new nodes discover existing peers.
- Provides initial network connectivity.
- Maintains an initial peer address book.

It should not be the authoritative source of repository data.

### C. Seed Peer

A seed peer:
- Runs continuously.
- Hosts selected public repositories.
- Provides higher repository availability.
- Helps new users clone repositories.

A single node may be both a bootstrap peer and a seed peer.

---

## 5. Networking Stack

```text
Application Layer
    |
    +-- Node announcements
    +-- Repository announcements
    +-- Repository inventory
    +-- Update notifications
    |
GossipSub
    |
libp2p Secure Transport
    |
TCP / QUIC
    |
Internet / Local Network
```

Use libp2p for peer identity, transport, peer discovery and messaging.

Use Kademlia DHT for discovering peers.

Use GossipSub for propagating announcements and update notifications.

Use an authenticated, encrypted transport supported by the chosen libp2p configuration. Do not treat DHT records or gossip messages as trusted merely because they arrive through the network.

---

## 6. Peer Discovery

A new node initially knows a small set of bootstrap addresses.

Discovery workflow:

```text
Node A starts
     |
     v
Load saved peer addresses
     |
     v
Connect to bootstrap peer
     |
     v
Join discovery network
     |
     v
Discover additional peers
     |
     v
Maintain peer address book
```

### Discovery methods

1. Bootstrap peer connections.
2. Kademlia DHT lookups.
3. Gossip-based peer announcements.
4. Previously saved peer addresses.

Peer discovery should work without the central Spring Boot API after the node has joined the network.

### Peer announcement

A node periodically publishes a signed announcement.

Example:

```json
{
  "type": "NODE_ANNOUNCEMENT",
  "version": 1,
  "peer_id": "peerforge:PEER_A",
  "protocol_version": 1,
  "features": [
    "GIT_REPLICATION",
    "GOSSIP",
    "SIGNED_REFS"
  ],
  "timestamp": 1790000000,
  "sequence": 15,
  "signature": "<SIGNATURE>"
}
```

The signature covers the canonical message payload, excluding the signature field itself.

Receiving nodes must validate the signature, timestamp and sequence before accepting or relaying the announcement.

---

## 7. Repository Discovery

A repository can be hosted by multiple peers.

The node must be able to determine:

- Which peers host the repository?
- Which peers are currently reachable?
- Which branches are available?
- Which peer has the required Git objects?

### Repository announcement

When a peer starts hosting a repository, it publishes:

```json
{
  "type": "REPOSITORY_ANNOUNCEMENT",
  "version": 1,
  "rid": "RID_123",
  "peer_id": "PEER_A",
  "visibility": "public",
  "default_branch": "main",
  "refs_digest": "SHA256_DIGEST",
  "sequence": 5,
  "timestamp": 1790000000,
  "signature": "<SIGNATURE>"
}
```

The announcement contains metadata, not the actual repository contents.

### Repository discovery workflow

```text
User requests repository
         |
         v
Check local storage
         |
         v
Check saved peer inventory
         |
         v
Query DHT / known peers
         |
         v
Receive repository announcements
         |
         v
Validate signatures
         |
         v
Build list of candidate peers
         |
         v
Select an available peer
```

Do not treat an announcement as proof that a peer is currently online.

Attempt an actual connection before reporting availability.

---

## 8. Gossip Protocol

GossipSub propagates network events.

Suggested topics:

```text
/peerforge/v1/nodes
/peerforge/v1/repositories
/peerforge/v1/repository-updates
```

### Message types

| Message | Purpose |
|---|---|
| NODE_ANNOUNCEMENT | Advertise peer identity |
| REPOSITORY_ANNOUNCEMENT | Advertise repository availability |
| REPOSITORY_UPDATE | Notify peers of changed references |
| PEER_GOODBYE | Notify peers of graceful shutdown |
| PROTOCOL_CAPABILITIES | Exchange supported features |

### Gossip rules

- All important announcements must be signed.
- Messages must have timestamps.
- Messages must include sequence numbers.
- Duplicate messages must be ignored.
- Expired messages must not be accepted as fresh announcements.
- Peers must rate-limit message processing.
- Gossip must never directly authorize a Git reference update.

Gossip is a notification and discovery mechanism, not the source of truth.

---

## 9. Repository Replication

Git handles actual repository synchronization.

The protocol uses Git's fetch and pack transfer mechanisms.

### Replication workflow

```text
Peer A                       Peer B
  |                            |
  |---- Repository Request --->|
  |                            |
  |<--- Repository Inventory --|
  |                            |
  |---- Fetch Negotiation ---->|
  |                            |
  |<---- Git Packfile ---------|
  |                            |
  |---- Verify Objects --------|
  |                            |
  |---- Update Local Refs -----|
  |                            |
  |---- Announce Availability ->|
```

The receiving peer must:

1. Establish an authenticated connection.
2. Verify the remote Peer ID.
3. Confirm the repository identity.
4. Negotiate the required Git objects.
5. Receive the packfile.
6. Validate received objects.
7. Validate the corresponding reference updates.
8. Store the objects and accepted references.
9. Announce the new inventory.

### Important

Do not implement your own Git object serialization or packfile format.

Use native Git operations or a maintained Git library.

---

## 10. Git Namespaces

Each peer must maintain its own reference namespace.

Example:

```text
refs/
    namespaces/
        PEER_A/
            refs/
                heads/
                    main
                    development

        PEER_B/
            refs/
                heads/
                    main

        PEER_C/
            refs/
                heads/
                    feature-x
```

All namespaces can share the same underlying Git object database.

This is inspired by Radicle's storage model.

### Why namespaces?

Suppose Alice and Bob both contribute to the same repository.

Alice's branch and Bob's branch should not overwrite each other.

Each peer publishes its own references.

A maintainer can later accept a contribution and update the canonical branch.

This also makes concurrent contributions non-destructive.

---

## 11. Signed Reference Updates

Git object hashes protect object integrity, but they do not independently establish who authorized a branch update.

Every peer must sign its reference inventory.

Example:

```json
{
  "rid": "RID_123",
  "peer_id": "PEER_A",
  "sequence": 8,
  "refs": {
    "refs/heads/main": "COMMIT_HASH_1",
    "refs/heads/dev": "COMMIT_HASH_2"
  },
  "timestamp": 1790000000,
  "signature": "<ED25519_SIGNATURE>"
}
```

The signature covers the canonical serialized content excluding the signature field.

Store the signed inventory as a Git object referenced by a PeerForge-specific ref, for example:

```text
refs/peerforge/sigrefs/PEER_A
```

### Verification

A receiving peer must:

1. Verify the signing key.
2. Verify the signature.
3. Check the repository ID.
4. Check the sequence number.
5. Reject stale or replayed updates.
6. Check that the signer is authorized to publish the relevant reference.
7. Validate that the referenced commit exists.

A valid signature proves authorship, not authorization.

Authorization must be checked against the repository identity document and delegate policy.

---

## 12. Push and Pull Semantics

PeerForge should follow a namespace-based contribution model inspired by Radicle.

### Push

When Alice runs:

```bash
peerforge push
```

The node:

1. Reads Alice's local branch.
2. Generates the required Git pack.
3. Transfers new Git objects to connected peers.
4. Updates Alice's own namespace.
5. Signs her reference inventory.
6. Publishes an update announcement.

A regular contributor should not be able to overwrite the repository's canonical branch directly.

### Pull

When Bob runs:

```bash
peerforge pull
```

The node:

1. Discovers relevant peers.
2. Requests their signed reference inventories.
3. Verifies their signatures.
4. Determines missing Git objects.
5. Fetches required objects.
6. Updates Bob's local stored copy.

### Canonical branch

For the MVP:

- The repository owner is the initial delegate.
- A threshold of one is used.
- Contributors publish their own branches.
- The owner approves and merges changes.
- Fast-forward updates are accepted.
- Non-fast-forward canonical updates require explicit authorization.

---

## 13. Update Propagation

When a peer changes a branch:

```text
Alice pushes a commit
       |
       v
Git objects updated
       |
       v
Signed refs generated
       |
       v
Gossip update published
       |
       v
Interested peers receive notification
       |
       v
Peers verify the announcement
       |
       v
Peers fetch missing Git objects
       |
       v
Local repository synchronized
```

Do not send entire repositories every time a commit is added.

Git's fetch negotiation should transfer only the objects required by the receiving peer.

---

## 14. Offline and Recovery Behaviour

PeerForge must support temporary disconnections.

If a peer disconnects:

- Keep its local Git data.
- Preserve its local reference namespaces.
- Queue local announcements.
- Retry synchronization when connectivity returns.
- Discover alternate peers when available.

If a transfer fails:

- Do not update accepted references prematurely.
- Retry the fetch.
- Validate the completed pack.
- Apply reference updates only after successful verification.

If the original repository owner goes offline, other peers can continue serving their existing copies.

A repository is available as long as at least one peer retains and serves the required data.

---

## 15. Private Repositories

Private repositories are outside the first MVP.

Future implementation requirements:

- Explicit authorized-peer lists.
- Encrypted data transfer.
- Repository encryption at rest if required.
- Secure key distribution.
- Key rotation.
- Revocation of future access.
- No public repository announcements containing private metadata.

Do not assume that removing a peer's authorization erases data it previously downloaded.

---

## 16. Collaborative Objects

Inspired by Radicle's COB model, future PeerForge versions should store issues and patches as Git-native objects.

Suggested namespaces:

```text
refs/cobs/peerforge.issue/<OBJECT_ID>
refs/cobs/peerforge.patch/<OBJECT_ID>
refs/cobs/peerforge.review/<OBJECT_ID>
```

Each collaborative object is represented by a commit DAG.

This allows multiple peers to contribute updates without requiring a central issue database.

For example:

- Alice creates an issue.
- Bob comments while offline.
- Charlie adds another comment.
- Their changes are replicated.
- The combined history preserves both contributions.

For the MVP, keep issues and pull requests in PostgreSQL.

---

## 17. Protocol Versioning

Every node must advertise:

- Protocol version.
- Supported features.
- Git capabilities.
- Supported signing algorithms.
- Supported message types.

Example:

```json
{
  "protocol_version": 1,
  "features": [
    "GOSSIP",
    "GIT_REPLICATION",
    "SIGNED_REFS"
  ]
}
```

Nodes with incompatible protocol versions must fail gracefully.

Never assume that every node runs the same PeerForge release.

---

## 18. Initial Protocol Scope

Implement only these components for the first release:

1. Ed25519 peer identities.
2. libp2p node startup.
3. Bootstrap connections.
4. Peer discovery.
5. Signed node announcements.
6. Signed repository announcements.
7. Git repository inventory.
8. Git packfile transfer.
9. Peer-specific Git namespaces.
10. Signed reference snapshots.
11. Basic replication recovery.

Defer private repositories, collaborative Git objects, multi-delegate governance and complex conflict resolution.

---

## 19. Protocol Success Criteria

The P2P protocol is considered functional when:

- Two nodes can discover each other.
- Both nodes can authenticate their peers.
- A node can announce a repository.
- Another node can discover that repository.
- The repository can be cloned through P2P.
- Git objects are verified.
- Reference updates are signed and validated.
- Replication works without central source-code storage.
- An alternate peer can serve the repository after the original publisher disconnects.

**Core principle: gossip discovers and announces; Git transfers and stores; cryptography verifies.**