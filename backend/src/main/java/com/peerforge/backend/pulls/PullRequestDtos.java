package com.peerforge.backend.pulls;

import com.peerforge.backend.git.browse.CommitInfo;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.OffsetDateTime;
import java.util.List;

public final class PullRequestDtos {

    private PullRequestDtos() {
    }

    public enum MergeStrategyType {
        MERGE_COMMIT,
        FAST_FORWARD,
        SQUASH
    }

    public record MergePullRequestRequest(
            MergeStrategyType strategy
    ) {
    }

    public record CreatePullRequestRequest(
            @NotBlank(message = "title is required")
            @Size(max = 200, message = "title must not exceed 200 characters")
            String title,

            @Size(max = 10000, message = "description must not exceed 10000 characters")
            String description,

            @NotBlank(message = "sourceRef is required")
            String sourceRef,

            String sourcePeerId,

            @NotBlank(message = "targetRef is required")
            String targetRef
    ) {
    }

    public record PullRequestResponse(
            String id,
            String rid,
            int prNumber,
            String title,
            String description,
            String authorUsername,
            String sourceRef,
            String sourcePeerId,
            String targetRef,
            String status,
            String mergedBy,
            String mergedCommitOid,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt,
            OffsetDateTime mergedAt
    ) {
        public static PullRequestResponse fromEntity(PullRequestEntity entity) {
            return new PullRequestResponse(
                    entity.getId().toString(),
                    entity.getRid(),
                    entity.getPrNumber(),
                    entity.getTitle(),
                    entity.getDescription(),
                    entity.getAuthorUsername(),
                    entity.getSourceRef(),
                    entity.getSourcePeerId(),
                    entity.getTargetRef(),
                    entity.getStatus(),
                    entity.getMergedBy(),
                    entity.getMergedCommitOid(),
                    entity.getCreatedAt(),
                    entity.getUpdatedAt(),
                    entity.getMergedAt()
            );
        }
    }

    public record DiffFileEntry(
            String oldPath,
            String newPath,
            String changeType,
            int additions,
            int deletions,
            boolean binary,
            boolean truncated,
            String patch
    ) {
    }

    public record PullRequestDiffResponse(
            int prNumber,
            String baseOid,
            String sourceOid,
            String targetOid,
            List<CommitInfo> commits,
            List<DiffFileEntry> files
    ) {
    }

    public record CreateCommentRequest(
            @NotBlank(message = "body is required")
            @Size(max = 10000, message = "comment body must not exceed 10000 characters")
            String body
    ) {
    }

    public record PullRequestCommentResponse(
            String id,
            String authorUsername,
            String body,
            OffsetDateTime createdAt
    ) {
        public static PullRequestCommentResponse fromEntity(PullRequestCommentEntity entity) {
            return new PullRequestCommentResponse(
                    entity.getId().toString(),
                    entity.getAuthorUsername(),
                    entity.getBody(),
                    entity.getCreatedAt()
            );
        }
    }
}
