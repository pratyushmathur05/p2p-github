package com.peerforge.backend.security;

import com.peerforge.backend.common.ResourceConflictException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

@Service
public class AuthService {

    public static final String ROLE_USER = "USER";
    public static final String ROLE_ADMIN = "ADMIN";

    private final UserStore userStore;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public AuthService(UserStore userStore, PasswordEncoder passwordEncoder, JwtService jwtService) {
        this.userStore = userStore;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    @Transactional
    public AuthDtos.UserProfileResponse register(AuthDtos.RegisterRequest request) {
        String username = request.username().trim();
        if (userStore.existsByUsername(username)) {
            throw new ResourceConflictException("Username already exists: " + username);
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        UserEntity user = new UserEntity(
                UUID.randomUUID(),
                username,
                passwordEncoder.encode(request.password()),
                ROLE_USER,
                now
        );
        UserEntity saved = userStore.save(user);
        return new AuthDtos.UserProfileResponse(saved.getUsername(), saved.getRole(), saved.getCreatedAt());
    }

    @Transactional(readOnly = true)
    public AuthDtos.AuthTokenResponse login(AuthDtos.LoginRequest request) {
        String username = request.username().trim();
        UserEntity user = userStore.findByUsername(username)
                .orElseThrow(() -> new BadCredentialsException("Invalid username or password"));

        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new BadCredentialsException("Invalid username or password");
        }

        String token = jwtService.generateToken(user.getUsername(), user.getRole());
        return new AuthDtos.AuthTokenResponse(token, "Bearer", user.getUsername(), jwtService.getExpirationSeconds());
    }

    @Transactional(readOnly = true)
    public AuthDtos.UserProfileResponse getProfile(String username) {
        return userStore.findByUsername(username)
                .map(u -> new AuthDtos.UserProfileResponse(u.getUsername(), u.getRole(), u.getCreatedAt()))
                .orElseThrow(() -> new BadCredentialsException("Authenticated user not found"));
    }
}
