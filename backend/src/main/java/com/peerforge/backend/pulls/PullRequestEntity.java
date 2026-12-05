package com.peerforge.backend.pulls;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "pull_requests")
public class PullRequestEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "rid", length = 64, nullable = false, updatable = false)
    private String rid;

    @Column(name = "pr_number", nullable = false, updatable = false)
    private int prNumber;

    @Column(name = "title", length = 200, nullable = false)
    private String title;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    @Column(name = "author_username", length = 64, nullable = false, updatable = false)
    private String authorUsername;

    @Column(name = "source_ref", length = 255, nullable = false, updatable = false)
    private String sourceRef;

    @Column(name = "source_peer_id", length = 128, updatable = false)
    private String sourcePeerId;

    @Column(name = "target_ref", length = 255, nullable = false, updatable = false)
    private String targetRef;

    @Column(name = "status", length = 16, nullable = false)
    private String status;

    @Column(name = "merged_by", length = 64)
    private String mergedBy;

    @Column(name = "merged_commit_oid", length = 40)
    private String mergedCommitOid;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    @Column(name = "merged_at")
    private OffsetDateTime mergedAt;

    protected PullRequestEntity() {
    }

    public PullRequestEntity(
            UUID id,
            String rid,
            int prNumber,
            String title,
            String description,
            String authorUsername,
            String sourceRef,
            String sourcePeerId,
            String targetRef,
            String status,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt
    ) {
        this.id = id;
        this.rid = rid;
        this.prNumber = prNumber;
        this.title = title;
        this.description = description;
        this.authorUsername = authorUsername;
        this.sourceRef = sourceRef;
        this.sourcePeerId = sourcePeerId;
        this.targetRef = targetRef;
        this.status = status;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public UUID getId() {
        return id;
    }

    public String getRid() {
        return rid;
    }

    public int getPrNumber() {
        return prNumber;
    }

    public String getTitle() {
        return title;
    }

    public String getDescription() {
        return description;
    }

    public String getAuthorUsername() {
        return authorUsername;
    }

    public String getSourceRef() {
        return sourceRef;
    }

    public String getSourcePeerId() {
        return sourcePeerId;
    }

    public String getTargetRef() {
        return targetRef;
    }

    public String getStatus() {
        return status;
    }

    public String getMergedBy() {
        return mergedBy;
    }

    public String getMergedCommitOid() {
        return mergedCommitOid;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }

    public OffsetDateTime getMergedAt() {
        return mergedAt;
    }

    public void markMerged(String mergedBy, String mergedCommitOid, OffsetDateTime now) {
        this.status = PullRequestService.STATUS_MERGED;
        this.mergedBy = mergedBy;
        this.mergedCommitOid = mergedCommitOid;
        this.mergedAt = now;
        this.updatedAt = now;
    }

    public void markClosed(OffsetDateTime now) {
        this.status = PullRequestService.STATUS_CLOSED;
        this.updatedAt = now;
    }
}
