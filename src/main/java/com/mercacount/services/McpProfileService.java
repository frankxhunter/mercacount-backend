package com.mercacount.services;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.mercacount.models.User;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;

@Service
public class McpProfileService {
    private final RefreshTokenService tokens;
    private final RestClient worker;
    private final boolean configured;

    public McpProfileService(RefreshTokenService tokens,
                             @Value("${MCP_PROFILE_KEY:}") String secret,
                             @Value("${MCP_WORKER_URL:https://mercacount-mcp.mercacount.workers.dev}") String origin) {
        this.tokens = tokens;
        this.configured = secret.matches("[a-f0-9]{64}");
        URI uri = URI.create(origin);
        if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null ||
                uri.getRawFragment() != null || !uri.getPath().matches("/?") ||
                !("https".equals(uri.getScheme()) || ("http".equals(uri.getScheme()) &&
                        ("127.0.0.1".equals(uri.getHost()) || "localhost".equals(uri.getHost()))))) {
            throw new IllegalArgumentException("Invalid MCP_WORKER_URL");
        }
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build());
        factory.setReadTimeout(Duration.ofSeconds(40));
        worker = RestClient.builder().baseUrl(origin).requestFactory(factory)
                .defaultHeaders(h -> h.setBearerAuth(secret)).build();
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Status(boolean active, boolean mercacount, boolean mercadona, String suffix, String apiKey) {
        @Override public String toString() { return "MCP status [redacted]"; }
    }

    public static class Failure extends RuntimeException {
        public final int status;
        public Failure(int status) { this.status = status; }
    }

    public Status status(User user) { return send(user, HttpMethod.GET, "", null); }
    public Status revoke(User user) { return send(user, HttpMethod.DELETE, "/key", null); }
    public Status unlink(User user, boolean shop) {
        return send(user, HttpMethod.DELETE, shop ? "/mercadona" : "/mercacount", null);
    }

    public Status linkShop(User user, String refreshToken, String deviceId) {
        if (refreshToken == null || !refreshToken.matches("\\S{1,8192}") ||
                (deviceId != null && !deviceId.matches("[a-zA-Z0-9_.-]{1,128}"))) throw new Failure(400);
        return send(user, HttpMethod.PUT, "/mercadona", deviceId == null ?
                Map.of("refreshToken", refreshToken) : Map.of("refreshToken", refreshToken, "deviceId", deviceId));
    }

    // El Worker rota el token inicial. No retener una transacción mientras vuelve a llamar a /auth/refresh.
    public Status linkMercaCount(User user, boolean create) {
        if (status(user).active() == create) throw new Failure(409);
        String bootstrap = tokens.createRefreshToken(user);
        try {
            return send(user, create ? HttpMethod.POST : HttpMethod.PUT, create ? "/key" : "/mercacount",
                    Map.of("refreshToken", bootstrap));
        } catch (RuntimeException e) {
            tokens.revokeRefreshToken(bootstrap);
            throw e;
        }
    }

    private Status send(User user, HttpMethod method, String path, Map<String, String> body) {
        if (!configured) throw new Failure(503);
        try {
            var req = worker.method(method).uri("/profiles/{id}" + path, user.getId());
            if (body != null) req.contentType(MediaType.APPLICATION_JSON).body(body);
            var response = req.retrieve().toEntity(JsonNode.class);
            JsonNode data = response.getBody();
            if (!response.getStatusCode().is2xxSuccessful() || data == null || !data.path("active").isBoolean()
                    || !data.path("mercacount").isBoolean() || !data.path("mercadona").isBoolean()) throw new Failure(502);
            boolean active = data.get("active").asBoolean();
            String suffix = active ? data.path("suffix").asText("") : null;
            String key = method == HttpMethod.POST ? data.path("apiKey").asText("") : null;
            if ((active && !suffix.matches("[a-f0-9]{6}")) ||
                    (key != null && (!active || !key.matches("mc_[a-f0-9]{64}_[a-f0-9]{64}") || !key.endsWith(suffix)))) {
                throw new Failure(502);
            }
            return new Status(active, data.get("mercacount").asBoolean(), data.get("mercadona").asBoolean(), suffix, key);
        } catch (RestClientResponseException e) {
            throw new Failure(switch (e.getStatusCode().value()) {
                case 400 -> 400;
                case 409 -> 409;
                case 429 -> 429;
                default -> 502;
            });
        } catch (RuntimeException e) {
            // No propagar cuerpos, cabeceras ni información del transporte a los logs o la web.
            throw new Failure(502);
        }
    }
}
