package com.peerforge.backend.repositories;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "repository_peers")
public class RepositoryPeerEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "rid", length = 64, nullable = false, updatable = false)
    private String rid;

    @Column(name = "peer_id", length = 128, nullable = false, updatable = false)
    private String peerId;

    @Column(name = "refs_digest", length = 64, nullable = false)
    private String refsDigest;

    @Column(name = "sigref_json", columnDefinition = "TEXT", nullable = false)
    private String sigrefJson;

    @Column(name = "last_synced_at", nullable = false)
    private OffsetDateTime lastSyncedAt;

    protected RepositoryPeerEntity() {
    }

    public RepositoryPeerEntity(
            UUID id,
            String rid,
            String peerId,
            String refsDigest,
            String sigrefJson,
            OffsetDateTime lastSyncedAt
    ) {
        this.id = id;
        this.rid = rid;
        this.peerId = peerId;
        this.refsDigest = refsDigest;
        this.sigrefJson = sigrefJson;
        this.lastSyncedAt = lastSyncedAt;
    }

    public UUID getId() {
        return id;
    }

    public String getRid() {
        return rid;
    }

    public String getPeerId() {
        return peerId;
    }

    public String getRefsDigest() {
        return refsDigest;
    }

    public String getSigrefJson() {
        return sigrefJson;
    }

    public OffsetDateTime getLastSyncedAt() {
        return lastSyncedAt;
    }

    public void updateSync(String refsDigest, String sigrefJson, OffsetDateTime lastSyncedAt) {
        this.refsDigest = refsDigest;
        this.sigrefJson = sigrefJson;
        this.lastSyncedAt = lastSyncedAt;
    }
}
