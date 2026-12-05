package com.peerforge.backend.repositories;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "repository_collaborators")
public class RepositoryCollaboratorEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "rid", length = 64, nullable = false, updatable = false)
    private String rid;

    @Column(name = "username", length = 64, nullable = false, updatable = false)
    private String username;

    @Column(name = "role", length = 32, nullable = false)
    private String role;

    @Column(name = "added_by", length = 64, nullable = false, updatable = false)
    private String addedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    protected RepositoryCollaboratorEntity() {
    }

    public RepositoryCollaboratorEntity(
            UUID id,
            String rid,
            String username,
            String role,
            String addedBy,
            OffsetDateTime createdAt
    ) {
        this.id = id;
        this.rid = rid;
        this.username = username;
        this.role = role;
        this.addedBy = addedBy;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getRid() {
        return rid;
    }

    public String getUsername() {
        return username;
    }

    public String getRole() {
        return role;
    }

    public String getAddedBy() {
        return addedBy;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }
}
