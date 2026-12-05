package com.peerforge.backend.repositories;

import java.time.OffsetDateTime;

public record RepositoryResponse(
        String rid,
        String name,
        String description,
        String creatorPeerId,
        String identityDocumentJson,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {
    public static RepositoryResponse fromEntity(RepositoryEntity entity) {
        return new RepositoryResponse(
                entity.getRid(),
                entity.getName(),
                entity.getDescription(),
                entity.getCreatorPeerId(),
                entity.getIdentityDocumentJson(),
                entity.getCreatedAt(),
                entity.getUpdatedAt()
        );
    }
}
