package com.mercacount.oauth;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.server.authorization.*;
import org.springframework.security.oauth2.server.authorization.authentication.*;
import org.springframework.security.oauth2.server.authorization.client.*;
import org.springframework.security.oauth2.server.authorization.config.annotation.web.configurers.OAuth2AuthorizationServerConfigurer;
import org.springframework.security.oauth2.server.authorization.settings.*;
import org.springframework.security.oauth2.server.authorization.token.*;
import org.springframework.security.oauth2.server.authorization.web.authentication.OAuth2AuthorizationCodeAuthenticationConverter;
import org.springframework.security.oauth2.server.authorization.web.authentication.OAuth2RefreshTokenAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import org.springframework.security.crypto.keygen.Base64StringKeyGenerator;
import com.mercacount.services.McpGrants;
import java.util.*;

@Configuration
public class McpOAuthConfig {
    static final String ISS = "https://api.mercacount.app";
    static final String WEB = "https://www.mercacount.app";
    static final String RESOURCE = WEB + "/mcp";
    private static final String WORKER = "mcp-worker";

    record Client(String id, String name, String redirectUri, String secret) {
        @Override public String toString() { return "[redacted]"; }
    }

    boolean confidential, cimd;
    final Set<String> methods = new LinkedHashSet<>();
    @Value("${MCP_CART_WRITE_ENABLED:false}") boolean write;
    @Value("${MCP_LIST_WRITE_ENABLED:false}") boolean listWrite;

    @Bean RegisteredClientRepository registeredClientRepository(JdbcTemplate db,
            @Value("${MCP_OAUTH_ENABLED:false}") boolean enabled,
            @Value("${MCP_OAUTH_CLIENTS:[]}") String config,
            @Value("${MCP_INTROSPECTION_SECRET:}") String secret) {
        if (!enabled) return new RegisteredClientRepository() {
            public RegisteredClient findById(String id) { return null; }
            public RegisteredClient findByClientId(String id) { return null; }
            public void save(RegisteredClient client) { throw new UnsupportedOperationException(); }
        };
        if (!secret.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Invalid MCP_INTROSPECTION_SECRET");
        var clients = new ArrayList<RegisteredClient>();
        clients.add(RegisteredClient.withId(WORKER).clientId(WORKER).clientSecret(encode(secret))
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(new AuthorizationGrantType("urn:mercacount:introspection-only")).build());
        Client[] configured;
        try { configured = new ObjectMapper().readValue(config, Client[].class); }
        catch (Exception ex) { throw new IllegalArgumentException("Invalid MCP_OAUTH_CLIENTS"); }
        if (configured.length == 0) throw new IllegalArgumentException("Missing MCP_OAUTH_CLIENTS");
        for (Client c : configured) {
            URI uri = URI.create(c.redirectUri);
            if (uri.getHost() == null || uri.getRawFragment() != null || uri.getRawUserInfo() != null ||
                    !("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost())))
                throw new IllegalArgumentException("Invalid redirect URI");
            var builder = RegisteredClient.withId(c.id).clientId(c.id).clientName(c.name).redirectUri(c.redirectUri)
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                    .clientSettings(ClientSettings.builder().requireProofKey(true).build())
                    .tokenSettings(TokenSettings.builder().accessTokenFormat(OAuth2TokenFormat.REFERENCE)
                            .authorizationCodeTimeToLive(Duration.ofMinutes(1)).accessTokenTimeToLive(Duration.ofMinutes(10))
                            .refreshTokenTimeToLive(McpGrants.SESSION_TTL).reuseRefreshTokens(false).build())
                    .scope("lists:read").scope("cart:read");
            if (write) builder.scope("cart:write");
            if (listWrite) builder.scope("lists:write");
            if (c.secret != null) {
                if (c.secret.length() < 16 || c.secret.equals(secret)) throw new IllegalArgumentException("Invalid client secret");
                builder.clientSecret(encode(c.secret)).clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                        .scope("offline_access");
                confidential = true;
                methods.add("client_secret_basic");
            } else {
                if (c.id.startsWith("https://")) {
                    Cimd.verify(c.id, c.redirectUri);
                    cimd = true;
                }
                methods.add("none");
                builder.clientAuthenticationMethod(ClientAuthenticationMethod.NONE);
            }
            clients.add(builder.build());
            if (db.update("update mcp_client set name=?,redirect_uri=? where id=?", c.name, c.redirectUri, c.id) == 0)
                db.update("insert into mcp_client(id,name,redirect_uri) values(?,?,?)", c.id, c.name, c.redirectUri);
        }
        return new InMemoryRegisteredClientRepository(clients);
    }

    private String encode(String secret) { return "{bcrypt}" + new BCryptPasswordEncoder().encode(secret); }

    @Bean AuthorizationServerSettings authorizationServerSettings() {
        return AuthorizationServerSettings.builder().issuer(ISS).build();
    }

    @Bean @Order(1) @ConditionalOnProperty(name="MCP_OAUTH_ENABLED", havingValue="true")
    SecurityFilterChain mcpTokenEndpoints(HttpSecurity http, McpAuthorizationStore store,
            RegisteredClientRepository clients, org.springframework.transaction.PlatformTransactionManager tm) throws Exception {
        var tx = new TransactionTemplate(tm);
        var config = OAuth2AuthorizationServerConfigurer.authorizationServer();
        var publicRefresh = new PublicRefreshClient(clients, store, tx);
        var keys = new Base64StringKeyGenerator(Base64.getUrlEncoder().withoutPadding(), 96);
        OAuth2TokenGenerator<OAuth2RefreshToken> rotating = context -> {
            if (!OAuth2TokenType.REFRESH_TOKEN.equals(context.getTokenType())) return null;
            var client = context.getRegisteredClient();
            if (!client.getClientAuthenticationMethods().contains(ClientAuthenticationMethod.NONE)
                    && !context.getAuthorizedScopes().contains("offline_access")) return null;
            var now = Instant.now();
            return new OAuth2RefreshToken(keys.generateKey(), now, now.plus(client.getTokenSettings().getRefreshTokenTimeToLive()));
        };
        return http.securityMatcher("/oauth2/token", "/oauth2/introspect", "/oauth2/revoke")
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable()).authorizeHttpRequests(r -> r.anyRequest().authenticated())
                .with(config, server -> server.authorizationService(store)
                        .tokenGenerator(new DelegatingOAuth2TokenGenerator(new OAuth2AccessTokenGenerator(), rotating))
                        .clientAuthentication(client -> client.authenticationConverter(publicRefresh)
                                .authenticationProvider(publicRefresh))
                        .tokenEndpoint(endpoint -> endpoint
                            .accessTokenRequestConverters(converters -> converters.removeIf(c ->
                                    !(c instanceof OAuth2AuthorizationCodeAuthenticationConverter ||
                                            c instanceof OAuth2RefreshTokenAuthenticationConverter)))
                            .authenticationProviders(providers -> {
                            providers.removeIf(p -> !(p instanceof OAuth2AuthorizationCodeAuthenticationProvider ||
                                    p instanceof OAuth2RefreshTokenAuthenticationProvider));
                            providers.replaceAll(p -> atomic(p, tx));
                        }))
                        .tokenRevocationEndpoint(endpoint -> endpoint.authenticationProviders(providers ->
                                providers.replaceAll(p -> atomic(p, tx))))
                        .tokenIntrospectionEndpoint(endpoint -> endpoint.authenticationProviders(providers -> {
                            providers.clear();
                            providers.add(new Introspect(store, clients, write, listWrite));
                        }))).build();
    }

    // Mantener el bloqueo FOR UPDATE hasta el consumo del código o la rotación.
    // Una reutilización denegada también debe confirmar la revocación en PostgreSQL.
    private AuthenticationProvider atomic(AuthenticationProvider provider, TransactionTemplate tx) {
        return new AuthenticationProvider() {
            public boolean supports(Class<?> type) { return provider.supports(type); }
            public Authentication authenticate(Authentication auth) {
                if (auth instanceof OAuth2AuthorizationGrantAuthenticationToken grant) {
                    // Al renovar se puede omitir el recurso y conservar la audiencia original.
                    var resource = grant.getAdditionalParameters().get("resource");
                    if (!(resource == null && auth instanceof OAuth2RefreshTokenAuthenticationToken)
                            && !RESOURCE.equals(resource))
                        throw new OAuth2AuthenticationException("invalid_target");
                }
                if (auth instanceof OAuth2RefreshTokenAuthenticationToken refresh &&
                        refresh.getPrincipal() instanceof OAuth2ClientAuthenticationToken client &&
                        !ClientAuthenticationMethod.NONE.equals(client.getClientAuthenticationMethod()) &&
                        !refresh.getScopes().isEmpty() && !refresh.getScopes().contains("offline_access"))
                    throw new OAuth2AuthenticationException("invalid_scope");
                Object result = tx.execute(status -> {
                    try { return provider.authenticate(auth); }
                    catch (OAuth2AuthenticationException e) { return e; }
                });
                if (result instanceof OAuth2AuthenticationException error) throw error;
                return (Authentication) result;
            }
        };
    }

    private record Introspect(McpAuthorizationStore store, RegisteredClientRepository clients,
                              boolean write, boolean listWrite) implements AuthenticationProvider {
        public boolean supports(Class<?> type) { return OAuth2TokenIntrospectionAuthenticationToken.class.isAssignableFrom(type); }
        public Authentication authenticate(Authentication auth) {
            var request = (OAuth2TokenIntrospectionAuthenticationToken) auth;
            if (!(request.getPrincipal() instanceof OAuth2ClientAuthenticationToken caller) ||
                    !caller.isAuthenticated() || !WORKER.equals(caller.getName()))
                throw new OAuth2AuthenticationException("invalid_client");
            var grant = store.findByToken(request.getToken(), OAuth2TokenType.ACCESS_TOKEN);
            var claims = OAuth2TokenIntrospection.builder(false);
            if (grant != null && grant.getAccessToken().isActive()) {
                var token = grant.getAccessToken().getToken();
                var client = clients.findById(grant.getRegisteredClientId());
                claims.active(true).issuer(ISS).subject(grant.getPrincipalName()).audience(RESOURCE)
                        .tokenType("Bearer").expiresAt(token.getExpiresAt()).issuedAt(token.getIssuedAt())
                        .clientId(client.getClientId()).claim("client_name", client.getClientName())
                        .claim("authorization_id", grant.getId());
                token.getScopes().stream().filter(scope -> write || !scope.equals("cart:write"))
                        .filter(scope -> listWrite || !scope.equals("lists:write")).forEach(claims::scope);
            }
            return new OAuth2TokenIntrospectionAuthenticationToken(request.getToken(), caller, claims.build());
        }
    }
}
