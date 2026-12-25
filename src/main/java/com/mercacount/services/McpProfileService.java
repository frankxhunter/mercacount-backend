package com.mercacount.services;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.mercacount.models.User;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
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
import java.util.List;

@Service
public class McpProfileService {
    private final RefreshTokenService tokens;
    private final RestClient worker;
    private final boolean configured;

    private final McpGrants grants;
    private final boolean writeEnabled;

    public McpProfileService(McpGrants grants,
                             @Value("${MCP_CART_WRITE_ENABLED:false}") boolean writeEnabled,
                             RefreshTokenService tokens,
                             @Value("${MCP_PROFILE_KEY:}") String secret,
                             @Value("${MCP_WORKER_URL:https://mercacount-mcp.mercacount.workers.dev}") String origin) {
        this.grants = grants;
        this.writeEnabled = writeEnabled;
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
    public record Status(boolean active, boolean mercacount, boolean mercadona, String suffix, String apiKey,
                         List<McpGrants.Grant> applications, boolean oauthEnabled, boolean writeEnabled) {
        @Override public String toString() { return "MCP status [redacted]"; }
    }

    public static class Failure extends RuntimeException {
        public final int status;
        public Failure(int status) { this.status = status; }
    }

    public boolean shopLinked(User user) {
        return request(user, HttpMethod.GET, "", null, JsonNode.class).path("mercadona").asBoolean(false);
    }

    public boolean listWriteEnabled(User user) {
        return request(user, HttpMethod.GET, "/list-write", null, JsonNode.class).path("enabled").asBoolean(false);
    }

    public Status status(User user) { return send(user, HttpMethod.GET, "", null); }
    public Status revoke(User user) { return send(user, HttpMethod.DELETE, "/key", null); }
    public Status disconnect(User user) {
        grants.revokeAll(user.getId());
        return send(user, HttpMethod.DELETE, "", null);
    }

    public void deleteAccountData(User user) {
        if (!configured) return;
        JsonNode data = request(user, HttpMethod.DELETE, "", null, JsonNode.class);
        if (data.path("active").asBoolean(true) || data.path("mercacount").asBoolean(true)
                || data.path("mercadona").asBoolean(true)) throw new Failure(502);
    }

    public Status revokeApplication(User user, String id) {
        if (!id.matches("[A-Za-z0-9_-]{1,128}") || !grants.revoke(user.getId(), id))
            throw new Failure(404);
        // Primero cerrar el acceso en introspección, incluso si falla la limpieza del Worker.
        request(user, HttpMethod.DELETE, "/grants/" + id, null, JsonNode.class);
        return status(user);
    }

    public record Change(String name, int current, int add, int quantity) {}
    public record Covered(String name, int current, int quantity) {}
    public record Skipped(String name, int quantity, String reason) {}
    public record Proposal(String previewId, String clientName, String expiresAt, boolean approved,
                           long listId, List<Change> changes, List<Covered> covered, List<Skipped> skipped) {}

    private String proposalPath(String id) {
        if (!id.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")) throw new Failure(404);
        return "/proposals/" + id;
    }

    public Proposal proposal(User user, String id) {
        Proposal proposal = request(user, HttpMethod.GET, proposalPath(id), null, Proposal.class);
        if (!id.equals(proposal.previewId()) || proposal.changes() == null ||
                proposal.covered() == null || proposal.skipped() == null) throw new Failure(502);
        return proposal;
    }

    public void decide(User user, String id, boolean approved) {
        if (approved && !writeEnabled) throw new Failure(409);
        var result = request(user, HttpMethod.POST, proposalPath(id), Map.of("approved", approved), JsonNode.class);
        if (!result.path("ok").isBoolean() || !result.get("ok").booleanValue()) throw new Failure(502);
    }

    public Status unlink(User user, boolean shop) {
        if (!shop) grants.cancelListProposals(user.getId());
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
        Status current = status(user);
        if (create && current.active()) throw new Failure(409);
        if (current.mercacount())
            return create ? send(user, HttpMethod.POST, "/key", null) : current;
        return bootstrap(user, create ? "/key" : "/mercacount");
    }

    private Status bootstrap(User user, String path) {
        String bootstrap = tokens.createMcpRefreshToken(user);
        try {
            return send(user, path.equals("/key") ? HttpMethod.POST : HttpMethod.PUT, path,
                    Map.of("refreshToken", bootstrap));
        } catch (RuntimeException e) {
            tokens.revokeRefreshToken(bootstrap);
            throw e;
        }
    }

    public void ensureMercaCount(User user) {
        try {
            JsonNode profile = request(user, HttpMethod.GET, "", null, JsonNode.class);
            if (!profile.path("mercacount").isBoolean()) throw new Failure(502);
            if (!profile.get("mercacount").asBoolean()) bootstrap(user, "/mercacount");
            else if (profile.path("renewMercaCount").asBoolean()) bootstrap(user, "/renew-mercacount");
        } catch (Failure e) {
            if (e.status != 409 || !status(user).mercacount()) throw e;
        }
    }

    private Status send(User user, HttpMethod method, String path, Map<String, String> body) {
        // Obtener permisos antes de emitir una clave que solo se muestra una vez.
        var applications = grants.list(user.getId());
        JsonNode data = request(user, method, path, body, JsonNode.class);
        if (!data.path("active").isBoolean()
                || !data.path("mercacount").isBoolean() || !data.path("mercadona").isBoolean()) throw new Failure(502);
        boolean active = data.get("active").asBoolean();
        String suffix = active ? data.path("suffix").asText("") : null;
        String key = method == HttpMethod.POST ? data.path("apiKey").asText("") : null;
        if ((active && !suffix.matches("[a-f0-9]{6}")) ||
                (key != null && (!active || !key.matches("mc_[a-f0-9]{64}_[a-f0-9]{64}") || !key.endsWith(suffix)))) {
            throw new Failure(502);
        }
        return new Status(active, data.get("mercacount").asBoolean(), data.get("mercadona").asBoolean(), suffix, key,
                applications, grants.allowsOAuth(user.getId()), writeEnabled);
    }

    private <T> T request(User user, HttpMethod method, String path, Object body, Class<T> type) {
        if (!configured) throw new Failure(503);
        try {
            var req = worker.method(method).uri("/profiles/{id}" + path, user.getId());
            if (method == HttpMethod.PUT && path.equals("/mercacount"))
                req.header(HttpHeaders.IF_NONE_MATCH, "*");
            if (body != null) req.contentType(MediaType.APPLICATION_JSON).body(body);
            var response = req.retrieve().toEntity(type);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) throw new Failure(502);
            return response.getBody();
        } catch (RestClientResponseException e) {
            throw new Failure(switch (e.getStatusCode().value()) {
                case 400, 404, 410 -> e.getStatusCode().value();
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
