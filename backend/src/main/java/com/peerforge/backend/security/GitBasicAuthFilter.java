package com.peerforge.backend.security;

import com.peerforge.backend.git.http.GitSmartHttpService;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

public class GitBasicAuthFilter extends OncePerRequestFilter {

    private static final String BASIC_PREFIX = "Basic ";

    private final UserStore userStore;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public GitBasicAuthFilter(
            UserStore userStore,
            PasswordEncoder passwordEncoder,
            JwtService jwtService
    ) {
        this.userStore = userStore;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String uri = request.getRequestURI();
        if (uri == null || !uri.startsWith("/git/")) {
            return true;
        }
        if ("POST".equalsIgnoreCase(request.getMethod()) && uri.endsWith("/git-receive-pack")) {
            return false;
        }
        if ("GET".equalsIgnoreCase(request.getMethod()) && uri.endsWith("/info/refs")) {
            String service = request.getParameter("service");
            return !GitSmartHttpService.SERVICE_RECEIVE_PACK.equals(service);
        }
        return true;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.startsWith(BASIC_PREFIX)) {
            rejectUnauthorized(response);
            return;
        }

        String encoded = header.substring(BASIC_PREFIX.length()).trim();
        String decoded;
        try {
            decoded = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            rejectUnauthorized(response);
            return;
        }

        int colonIdx = decoded.indexOf(':');
        if (colonIdx <= 0) {
            rejectUnauthorized(response);
            return;
        }

        String username = decoded.substring(0, colonIdx);
        String secret = decoded.substring(colonIdx + 1);
        if (username.isBlank() || secret.isEmpty()) {
            rejectUnauthorized(response);
            return;
        }

        Optional<UserEntity> userOpt = userStore.findByUsername(username);
        if (userOpt.isEmpty()) {
            rejectUnauthorized(response);
            return;
        }

        UserEntity user = userOpt.get();
        if (!matchesPasswordOrJwt(user, secret)) {
            rejectUnauthorized(response);
            return;
        }

        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(
                        user.getUsername(),
                        null,
                        List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole()))
                );
        authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
        SecurityContextHolder.getContext().setAuthentication(authentication);
        filterChain.doFilter(request, response);
    }

    private boolean matchesPasswordOrJwt(UserEntity user, String secret) {
        if (passwordEncoder.matches(secret, user.getPasswordHash())) {
            return true;
        }
        try {
            JwtService.JwtClaims claims = jwtService.parseAndValidate(secret);
            return user.getUsername().equals(claims.username());
        } catch (JwtException | IllegalArgumentException ex) {
            return false;
        }
    }

    private void rejectUnauthorized(HttpServletResponse response) throws IOException {
        SecurityContextHolder.clearContext();
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"PeerForge Git\"");
        response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Authentication required for git-receive-pack");
    }
}
