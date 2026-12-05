package com.peerforge.backend.repositories;

import java.time.OffsetDateTime;

public record RepositoryResponse(
        String rid,
        String name,
        String description,
        String creatorPeerId,
        String ownerUsername,
        boolean allowForcePush,
        String identityDocumentJson,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {
    public RepositoryResponse(
            String rid,
            String name,
            String description,
            String creatorPeerId,
            String identityDocumentJson,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt
    ) {
        this(rid, name, description, creatorPeerId, null, false, identityDocumentJson, createdAt, updatedAt);
    }

    public static RepositoryResponse fromEntity(RepositoryEntity entity) {
        return new RepositoryResponse(
                entity.getRid(),
                entity.getName(),
                entity.getDescription(),
                entity.getCreatorPeerId(),
                entity.getOwnerUsername(),
                entity.isAllowForcePush(),
                entity.getIdentityDocumentJson(),
                entity.getCreatedAt(),
                entity.getUpdatedAt()
        );
    }
}
