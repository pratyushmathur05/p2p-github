package com.peerforge.backend.pulls;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "pull_request_comments")
public class PullRequestCommentEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "pull_request_id", nullable = false, updatable = false)
    private UUID pullRequestId;

    @Column(name = "author_username", length = 64, nullable = false, updatable = false)
    private String authorUsername;

    @Column(name = "body", columnDefinition = "TEXT", nullable = false)
    private String body;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    protected PullRequestCommentEntity() {
    }

    public PullRequestCommentEntity(
            UUID id,
            UUID pullRequestId,
            String authorUsername,
            String body,
            OffsetDateTime createdAt
    ) {
        this.id = id;
        this.pullRequestId = pullRequestId;
        this.authorUsername = authorUsername;
        this.body = body;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getPullRequestId() {
        return pullRequestId;
    }

    public String getAuthorUsername() {
        return authorUsername;
    }

    public String getBody() {
        return body;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }
}
