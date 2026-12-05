package com.peerforge.cli.client;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

public class PeerForgeApiClient {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

    private final String baseUrl;
    private final String token;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public PeerForgeApiClient(String rawBaseUrl) {
        this(rawBaseUrl, null);
    }

    public PeerForgeApiClient(String rawBaseUrl, String token) {
        this.baseUrl = validateAndNormalizeBaseUrl(rawBaseUrl);
        this.token = (token != null && !token.isBlank()) ? token.trim() : null;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .build();
        this.objectMapper = createObjectMapper();
    }

    public static ObjectMapper createObjectMapper() {
        return new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .enable(SerializationFeature.INDENT_OUTPUT);
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public ApiDtos.P2PStatusDto getP2PStatus() {
        return send("GET", "/api/v1/p2p/status", null, new TypeReference<>() {});
    }

    public ApiDtos.UserProfileDto register(String username, String password) {
        ApiDtos.AuthCredentialsDto body = new ApiDtos.AuthCredentialsDto(username, password);
        return send("POST", "/api/v1/auth/register", body, new TypeReference<>() {});
    }

    public ApiDtos.AuthTokenDto login(String username, String password) {
        ApiDtos.AuthCredentialsDto body = new ApiDtos.AuthCredentialsDto(username, password);
        return send("POST", "/api/v1/auth/login", body, new TypeReference<>() {});
    }

    public ApiDtos.RepositoryDto createRepository(String name, String description, String creatorPeerId, String nonce) {
        ApiDtos.CreateRepositoryDto body = new ApiDtos.CreateRepositoryDto(name, description, creatorPeerId, nonce);
        return send("POST", "/api/v1/repositories", body, new TypeReference<>() {});
    }

    public List<ApiDtos.RepositoryDto> listRepositories() {
        return send("GET", "/api/v1/repositories", null, new TypeReference<>() {});
    }

    public ApiDtos.RepositoryDto getRepository(String rid) {
        return send("GET", "/api/v1/repositories/" + encodePath(rid), null, new TypeReference<>() {});
    }

    public List<ApiDtos.GitRefDto> listRefs(String rid, String peerId) {
        String path = "/api/v1/repositories/" + encodePath(rid) + "/refs";
        if (peerId != null && !peerId.isBlank()) {
            path += "?peerId=" + encodeQuery(peerId.trim());
        }
        return send("GET", path, null, new TypeReference<>() {});
    }

    public ApiDtos.AnnounceResultDto announceRepository(String rid) {
        return send("POST", "/api/v1/repositories/" + encodePath(rid) + "/announce", "", new TypeReference<>() {});
    }

    public ApiDtos.SyncResultDto syncRepository(String rid, String peerId) {
        String path = "/api/v1/repositories/" + encodePath(rid) + "/sync";
        if (peerId != null && !peerId.isBlank()) {
            path += "?peerId=" + encodeQuery(peerId.trim());
        }
        return send("POST", path, "", new TypeReference<>() {});
    }

    public String prettyJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize JSON output", e);
        }
    }

    private <T> T send(String method, String path, Object body, TypeReference<T> responseType) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/json");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }

        if (body == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else if (body instanceof String s && s.isEmpty()) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            try {
                String json = objectMapper.writeValueAsString(body);
                builder.header("Content-Type", "application/json");
                builder.method(method, HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
            } catch (JsonProcessingException e) {
                throw new PeerForgeApiException("Failed to serialize request body", e);
            }
        }

        HttpResponse<String> response;
        try {
            response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PeerForgeApiException("Request interrupted", e);
        } catch (IOException e) {
            throw new PeerForgeApiException(
                    "Unable to reach PeerForge backend at " + baseUrl + ": " + e.getMessage(), e);
        }

        int status = response.statusCode();
        String respBody = response.body();
        if (status < 200 || status >= 300) {
            throw new PeerForgeApiException(status, formatErrorMessage(status, respBody));
        }

        try {
            return objectMapper.readValue(respBody, responseType);
        } catch (JsonProcessingException e) {
            throw new PeerForgeApiException(status, "Invalid JSON response from server: " + e.getMessage());
        }
    }

    private String formatErrorMessage(int status, String respBody) {
        if (respBody != null && !respBody.isBlank()) {
            try {
                ApiDtos.ApiErrorDto err = objectMapper.readValue(respBody, ApiDtos.ApiErrorDto.class);
                if (err.message() != null && !err.message().isBlank()) {
                    return "HTTP " + status + ": " + err.message();
                }
                if (err.error() != null && !err.error().isBlank()) {
                    return "HTTP " + status + ": " + err.error();
                }
            } catch (JsonProcessingException ignored) {
                // Fall back to raw response summary below.
            }
            return "HTTP " + status + ": " + respBody.trim();
        }
        return "HTTP " + status + " error from PeerForge backend";
    }

    static String validateAndNormalizeBaseUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new PeerForgeApiException(0, "Invalid --api-url: URL must not be blank");
        }
        String trimmed = raw.trim();
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            throw new PeerForgeApiException("Invalid --api-url '" + raw + "': " + e.getMessage(), e);
        }
        String scheme = uri.getScheme();
        if ((!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                || uri.getHost() == null || uri.getHost().isBlank()) {
            throw new PeerForgeApiException(0, "Invalid --api-url '" + raw + "': expected http(s)://host[:port]");
        }
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static String encodePath(String segment) {
        return URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String encodeQuery(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
