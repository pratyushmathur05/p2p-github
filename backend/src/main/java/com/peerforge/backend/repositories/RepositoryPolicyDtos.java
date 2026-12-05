package com.peerforge.backend.repositories;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.OffsetDateTime;

public final class RepositoryPolicyDtos {

    private RepositoryPolicyDtos() {
    }

    public record AddCollaboratorRequest(
            @NotBlank(message = "username is required")
            String username
    ) {
    }

    public record CollaboratorResponse(
            String username,
            String role,
            String addedBy,
            OffsetDateTime createdAt
    ) {
        public static CollaboratorResponse fromEntity(RepositoryCollaboratorEntity entity) {
            return new CollaboratorResponse(
                    entity.getUsername(),
                    entity.getRole(),
                    entity.getAddedBy(),
                    entity.getCreatedAt()
            );
        }
    }

    public record RepositorySettingsRequest(
            @NotNull(message = "allowForcePush is required")
            Boolean allowForcePush
    ) {
    }

    public record RepositorySettingsResponse(
            String rid,
            boolean allowForcePush
    ) {
    }
}
