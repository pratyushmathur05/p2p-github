package com.peerforge.backend.repositories;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateRepositoryRequest(
        @NotBlank(message = "Repository name is required")
        @Size(max = 100, message = "Repository name must not exceed 100 characters")
        String name,

        @Size(max = 2000, message = "Description must not exceed 2000 characters")
        String description,

        @NotBlank(message = "Creator Peer ID is required")
        @Size(max = 128, message = "Creator Peer ID must not exceed 128 characters")
        String creatorPeerId,

        @Size(max = 128, message = "Nonce must not exceed 128 characters")
        String nonce
) {
}
