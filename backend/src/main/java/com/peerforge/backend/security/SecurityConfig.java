package com.peerforge.backend.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.peerforge.backend.common.GlobalExceptionHandler;
import com.peerforge.backend.config.DesktopProperties;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@EnableConfigurationProperties(DesktopProperties.class)
public class SecurityConfig {

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtService jwtService,
            UserStore userStore,
            PasswordEncoder passwordEncoder,
            ObjectMapper objectMapper,
            DesktopProperties desktopProperties
    ) throws Exception {
        JwtAuthenticationFilter jwtAuthenticationFilter = new JwtAuthenticationFilter(jwtService);
        GitBasicAuthFilter gitBasicAuthFilter = new GitBasicAuthFilter(userStore, passwordEncoder, jwtService);

        return http
                .cors(Customizer.withDefaults())
                .csrf(AbstractHttpConfigurer::disable)
                .headers(headers -> {
                    if (desktopProperties.isUiEnabled()) {
                        headers.frameOptions(frame -> frame.disable());
                    }
                })
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((request, response, authException) ->
                                writeJsonError(response, objectMapper, HttpStatus.UNAUTHORIZED, "Authentication required"))
                        .accessDeniedHandler((request, response, accessDeniedException) ->
                                writeJsonError(response, objectMapper, HttpStatus.FORBIDDEN, "Access denied"))
                )
                .authorizeHttpRequests(auth -> {
                    auth.requestMatchers(HttpMethod.OPTIONS, "/**").permitAll();
                    auth.requestMatchers(HttpMethod.POST, "/api/v1/auth/register", "/api/v1/auth/login").permitAll();
                    auth.requestMatchers("/git/**").permitAll();
                    if (desktopProperties.isUiEnabled()) {
                        auth.requestMatchers(
                                HttpMethod.GET,
                                "/",
                                "/index.html",
                                "/login",
                                "/register",
                                "/p2p",
                                "/repos",
                                "/repos/**",
                                "/assets/**",
                                "/peerforge-guide.pdf",
                                "/favicon.ico",
                                "/robots.txt",
                                "/manifest.webmanifest"
                        ).permitAll();
                    }
                    auth.requestMatchers("/api/v1/**").authenticated();
                    auth.anyRequest().authenticated();
                })
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(gitBasicAuthFilter, JwtAuthenticationFilter.class)
                .build();
    }

    private static void writeJsonError(
            HttpServletResponse response,
            ObjectMapper objectMapper,
            HttpStatus status,
            String message
    ) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        GlobalExceptionHandler.ApiError body = new GlobalExceptionHandler.ApiError(
                status.value(),
                status.getReasonPhrase(),
                message,
                OffsetDateTime.now(ZoneOffset.UTC)
        );
        objectMapper.writeValue(response.getOutputStream(), body);
    }
}
