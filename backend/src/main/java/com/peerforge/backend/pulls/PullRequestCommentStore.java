package com.peerforge.backend.pulls;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface PullRequestCommentStore extends JpaRepository<PullRequestCommentEntity, UUID> {

    List<PullRequestCommentEntity> findByPullRequestIdOrderByCreatedAtAsc(UUID pullRequestId);
}
