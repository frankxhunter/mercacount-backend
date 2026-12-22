package com.mercacount.oauth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mercacount.services.CurrentUserService;
import com.mercacount.services.McpProfileService;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.authentication.*;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.context.*;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.security.*;
import java.util.*;

import static com.mercacount.oauth.McpAuthorizationStore.*;
import static com.mercacount.oauth.McpOAuthConfig.*;

@RestController
@ConditionalOnProperty(name="MCP_OAUTH_ENABLED", havingValue="true")
public class McpConsent {
    private static final String COOKIE = "__Host-mcp-";
    private static final String PATH = "/api/me/mcp/consent/{ref}";
    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcTemplate db;
    private final RegisteredClientRepository clients;
    private final CurrentUserService users;
    private final McpProfileService profiles;
    private final ObjectMapper json;
    private final McpOAuthConfig options;
    private final McpAuthorizationStore store;
    private final OAuth2AuthorizationCodeRequestAuthenticationProvider provider;
    private final AuthorizationServerSettings settings;

    public McpConsent(JdbcTemplate db, RegisteredClientRepository clients, CurrentUserService users,
                      McpProfileService profiles, ObjectMapper json, McpOAuthConfig options,
                      McpAuthorizationStore store, AuthorizationServerSettings settings) {
        this.db = db;
        this.clients = clients;
        this.users = users;
        this.profiles = profiles;
        this.json = json;
        this.options = options;
        this.store = store;
        this.settings = settings;
        // La aprobación se registra por autorización, nunca se reutiliza por cliente.
        this.provider = new OAuth2AuthorizationCodeRequestAuthenticationProvider(clients, store,
                new InMemoryOAuth2AuthorizationConsentService());
    }

    // Impedir que el manejador global escriba datos de solicitudes o excepciones de transporte.
    @ExceptionHandler(Exception.class)
    ResponseEntity<?> error(Exception failure) {
        HttpStatusCode status = failure instanceof ResponseStatusException e ? e.getStatusCode()
                : failure instanceof org.springframework.http.converter.HttpMessageNotReadableException
                        ? HttpStatus.BAD_REQUEST : HttpStatus.INTERNAL_SERVER_ERROR;
        if (failure instanceof McpProfileService.Failure e) status = HttpStatusCode.valueOf(e.status);
        // Un 403 vacío está reservado a sesiones web caducadas en el interceptor de Angular.
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(Map.of("error", "consent_unavailable"));
    }

    @GetMapping("/.well-known/oauth-authorization-server")
    Map<String, Object> metadata() {
        var scopes = new ArrayList<>(List.of("lists:read", "cart:read"));
        if (options.write) scopes.add("cart:write");
        if (options.listWrite) scopes.add("lists:write");
        if (options.confidential) scopes.add("offline_access");
        var data = new HashMap<String, Object>();
        data.put("issuer", ISS);
        data.put("authorization_endpoint", ISS + "/oauth2/authorize");
        data.put("token_endpoint", ISS + "/oauth2/token");
        data.put("introspection_endpoint", ISS + "/oauth2/introspect");
        data.put("revocation_endpoint", ISS + "/oauth2/revoke");
        data.put("authorization_response_iss_parameter_supported", true);
        data.put("client_id_metadata_document_supported", options.cimd);
        data.put("response_types_supported", List.of("code"));
        data.put("grant_types_supported", options.confidential ? List.of("authorization_code","refresh_token") : List.of("authorization_code"));
        data.put("code_challenge_methods_supported", List.of("S256"));
        data.put("token_endpoint_auth_methods_supported", options.methods);
        data.put("scopes_supported", scopes);
        return data;
    }

    record Pending(String clientId, String redirectUri, String state, String challenge, Set<String> scopes) {}
    record Decision(Boolean approved, Set<String> scopes) {}

    private String random() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private void check(boolean valid) {
        if (!valid) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    }

    @GetMapping("/oauth2/authorize")
    void start(HttpServletRequest request, HttpServletResponse response) throws IOException {
        var id = request.getParameter("client_id");
        check(id != null && !id.isBlank());
        var client = clients.findByClientId(id);
        var redirect = request.getParameter("redirect_uri");
        var challenge = request.getParameter("code_challenge");
        check(request.getParameterMap().values().stream().allMatch(v -> v.length == 1));
        check(client != null && redirect != null && client.getRedirectUris().contains(redirect));
        check("code".equals(request.getParameter("response_type")) && RESOURCE.equals(request.getParameter("resource")));
        check(challenge != null && challenge.matches("[A-Za-z0-9_-]{43}") &&
                "S256".equals(request.getParameter("code_challenge_method")));
        // Respetar siempre un alcance explícito, incluso si se pide solo lectura.
        String defaults = options.listWrite ? "lists:read lists:write" : "lists:read";
        var scope = Objects.requireNonNullElse(request.getParameter("scope"), defaults);
        var scopes = new LinkedHashSet<>(List.of(scope.split(" ")));
        check(client.getScopes().containsAll(scopes) && hasRead(scopes));
        var pending = new Pending(id, redirect, request.getParameter("state"), challenge, scopes);
        var ref = random();
        var browser = random();
        db.update("delete from mcp_consent where expires_at<=?", now());
        db.update("insert into mcp_consent(ref,browser_hash,request_data,expires_at) values(?,?,?,?)",
                hash(ref), hash(browser), json.writeValueAsString(pending), now() + 300);
        var cookie = new Cookie(COOKIE + ref, browser);
        cookie.setSecure(true);
        cookie.setHttpOnly(true);
        cookie.setPath("/");
        cookie.setAttribute("SameSite", "Lax");
        cookie.setMaxAge(300);
        response.addCookie(cookie);
        response.setHeader("Referrer-Policy", "no-referrer");
        response.sendRedirect(WEB + "/oauth/consent/" + ref);
    }

    private boolean hasRead(Set<String> scopes) {
        if (scopes.contains("lists:write") && !scopes.contains("lists:read")) return false;
        if (scopes.contains("cart:write"))
            return scopes.contains("lists:read") && scopes.contains("cart:read");
        return scopes.contains("lists:read") || scopes.contains("cart:read");
    }

    private Pending pending(String ref, HttpServletRequest request, long owner, boolean consume) throws IOException {
        if (!store.allowsOAuth(owner)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        check(WEB.equals(request.getHeader("Origin")) && request.getCookies() != null);
        var cookie = Arrays.stream(request.getCookies()).filter(c -> c.getName().equals(COOKIE + ref))
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
        String where = " where ref=? and browser_hash=? and expires_at>? and owner_id=?";
        String digest = hash(ref), browser = hash(cookie.getValue());
        if (!consume) db.update("update mcp_consent set owner_id=? where ref=? and browser_hash=? and owner_id is null",
                owner, digest, browser);
        var rows = db.queryForList("select request_data from mcp_consent" + where, String.class, digest, browser, now(), owner);
        check(rows.size() == 1);
        if (consume) check(db.update("delete from mcp_consent" + where, digest, browser, now(), owner) == 1);
        var data = json.readValue(rows.getFirst(), Pending.class);
        var client = clients.findByClientId(data.clientId);
        check(client != null && client.getRedirectUris().contains(data.redirectUri) && client.getScopes().containsAll(data.scopes));
        return data;
    }

    @GetMapping(PATH)
    Map<String, Object> detail(@PathVariable String ref, Principal principal, HttpServletRequest request) throws IOException {
        var user = users.get(principal);
        var data = pending(ref, request, user.getId(), false);
        // Algunos clientes envían todos los permisos del emisor al conectar.
        var available = new LinkedHashSet<>(data.scopes);
        if (available.contains("cart:read") && !profiles.shopLinked(user)) {
            available.removeAll(Set.of("cart:read", "cart:write"));
            check(hasRead(available));
        }
        return Map.of("clientId", data.clientId, "clientName", clients.findByClientId(data.clientId).getClientName(),
                "scopes", available, "email", user.getEmail());
    }

    @PostMapping(PATH)
    Map<String, String> decide(@PathVariable String ref, Principal principal, HttpServletRequest request,
                               @RequestBody Decision decision) throws IOException {
        var user = users.get(principal);
        var data = pending(ref, request, user.getId(), true);
        check(decision.approved != null);
        // Conservar sin modificación la URL exacta registrada, incluidos parámetros ya codificados.
        var callback = UriComponentsBuilder.newInstance().queryParam("iss", "{issuer}");
        Map<String,String> params = new HashMap<>(Map.of("issuer", ISS));
        if (data.state != null) {
            callback.queryParam("state", "{state}");
            params.put("state", data.state);
        }
        if (!decision.approved) {
            callback.queryParam("error", "access_denied");
        } else {
            check(decision.scopes != null && hasRead(decision.scopes) && data.scopes.containsAll(decision.scopes));
            if (decision.scopes.contains("cart:read")) check(profiles.shopLinked(user));
            if (decision.scopes.contains("lists:read")) profiles.ensureMercaCount(user);
            var auth = UsernamePasswordAuthenticationToken.authenticated(Long.toString(user.getId()), null, List.of());
            var codeRequest = new OAuth2AuthorizationCodeRequestAuthenticationToken(ISS + "/oauth2/authorize",
                    data.clientId, auth, data.redirectUri, data.state, decision.scopes,
                    Map.of("code_challenge", data.challenge, "code_challenge_method", "S256", "resource", RESOURCE));
            AuthorizationServerContextHolder.setContext(new AuthorizationServerContext() {
                public String getIssuer() { return ISS; }
                public AuthorizationServerSettings getAuthorizationServerSettings() { return settings; }
            });
            try {
                var result = (OAuth2AuthorizationCodeRequestAuthenticationToken) provider.authenticate(codeRequest);
                callback.queryParam("code", result.getAuthorizationCode().getTokenValue());
            } finally { AuthorizationServerContextHolder.resetContext(); }
        }
        String query = callback.encode().buildAndExpand(params).getQuery();
        return Map.of("redirectUrl", data.redirectUri + (data.redirectUri.contains("?") ? "&" : "?") + query);
    }
}
