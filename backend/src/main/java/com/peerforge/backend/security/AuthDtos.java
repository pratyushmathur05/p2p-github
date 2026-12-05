package com.peerforge.backend.security;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.OffsetDateTime;

public final class AuthDtos {

    private AuthDtos() {
    }

    public record RegisterRequest(
            @NotBlank(message = "username is required")
            @Size(min = 3, max = 64, message = "username must be between 3 and 64 characters")
            @Pattern(regexp = "^[a-zA-Z0-9._-]+$", message = "username may only contain letters, digits, '.', '_', and '-'")
            String username,

            @NotBlank(message = "password is required")
            @Size(min = 6, max = 128, message = "password must be between 6 and 128 characters")
            String password
    ) {
    }

    public record LoginRequest(
            @NotBlank(message = "username is required")
            String username,

            @NotBlank(message = "password is required")
            String password
    ) {
    }

    public record UserProfileResponse(
            String username,
            String role,
            OffsetDateTime createdAt
    ) {
    }

    public record AuthTokenResponse(
            String token,
            String tokenType,
            String username,
            long expiresIn
    ) {
    }
}
