package com.peerforge.backend.repositories;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;

@Entity
@Table(name = "repositories")
public class RepositoryEntity {

    @Id
    @Column(name = "rid", length = 64, nullable = false, updatable = false)
    private String rid;

    @Column(name = "name", length = 100, nullable = false)
    private String name;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    @Column(name = "creator_peer_id", length = 128, nullable = false, updatable = false)
    private String creatorPeerId;

    @Column(name = "owner_username", length = 64)
    private String ownerUsername;

    @Column(name = "allow_force_push", nullable = false)
    private boolean allowForcePush;

    @Column(name = "next_pr_number", nullable = false)
    private int nextPrNumber = 1;

    @Column(name = "identity_document_json", columnDefinition = "TEXT", nullable = false, updatable = false)
    private String identityDocumentJson;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    protected RepositoryEntity() {
    }

    public RepositoryEntity(
            String rid,
            String name,
            String description,
            String creatorPeerId,
            String identityDocumentJson,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt
    ) {
        this(rid, name, description, creatorPeerId, null, identityDocumentJson, createdAt, updatedAt);
    }

    public RepositoryEntity(
            String rid,
            String name,
            String description,
            String creatorPeerId,
            String ownerUsername,
            String identityDocumentJson,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt
    ) {
        this.rid = rid;
        this.name = name;
        this.description = description;
        this.creatorPeerId = creatorPeerId;
        this.ownerUsername = ownerUsername;
        this.identityDocumentJson = identityDocumentJson;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public String getRid() {
        return rid;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public String getCreatorPeerId() {
        return creatorPeerId;
    }

    public String getOwnerUsername() {
        return ownerUsername;
    }

    public boolean isAllowForcePush() {
        return allowForcePush;
    }

    public void setAllowForcePush(boolean allowForcePush) {
        this.allowForcePush = allowForcePush;
    }

    public int getNextPrNumber() {
        return nextPrNumber;
    }

    public int allocateNextPrNumber() {
        return nextPrNumber++;
    }

    public String getIdentityDocumentJson() {
        return identityDocumentJson;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }
}
