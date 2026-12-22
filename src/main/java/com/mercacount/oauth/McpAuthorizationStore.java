package com.mercacount.oauth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mercacount.services.McpGrants;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.server.authorization.*;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.*;
import java.time.Instant;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;

@Service
public class McpAuthorizationStore implements OAuth2AuthorizationService, McpGrants {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final JdbcTemplate db;
    private final SecretKeySpec key;
    private final Set<Long> pilots;
    private final RegisteredClientRepository clients;

    public McpAuthorizationStore(JdbcTemplate db, @Value("${MCP_OAUTH_KEY:}") String secret,
                                 RegisteredClientRepository clients, @Value("${MCP_OAUTH_ENABLED:false}") boolean enabled,
                                 @Value("${MCP_OAUTH_PILOT_IDS:}") String pilotIds) {
        this.db = db;
        this.clients = clients;
        var ids = new HashSet<Long>();
        if (!pilotIds.isBlank()) {
            for (String value : pilotIds.split(",", -1)) {
                long id = Long.parseLong(value.trim());
                if (id <= 0) throw new IllegalArgumentException("Invalid MCP_OAUTH_PILOT_IDS");
                ids.add(id);
            }
        }
        pilots = Set.copyOf(ids);
        if (enabled && !secret.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Invalid MCP_OAUTH_KEY");
        key = enabled ? new SecretKeySpec(HexFormat.of().parseHex(secret), "AES") : null;
    }

    @Override public boolean allowsOAuth(long userId) {
        return key != null && (pilots.isEmpty() || pilots.contains(userId));
    }

    static String hash(String value) {
        if (value == null) return null;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8)));
        } catch (GeneralSecurityException ex) { throw new IllegalStateException(ex); }
    }

    static long now() { return Instant.now().getEpochSecond(); }

    // Persistir únicamente campos conocidos del contrato OAuth. No deserializar clases de Spring.
    record Token(String value, long issued, long expires) {
        static Token of(OAuth2Authorization.Token<?> token) {
            if (token == null) return null;
            var t = token.getToken();
            return new Token(t.getTokenValue(), t.getIssuedAt().getEpochSecond(), t.getExpiresAt().getEpochSecond());
        }
        Instant start() { return Instant.ofEpochSecond(issued); }
        Instant end() { return Instant.ofEpochSecond(expires); }
        @Override public String toString() { return "[redacted]"; }
    }
    record Data(String redirect, String challenge, Token code, Token access, Token refresh, Set<String> scopes) {}

    private String encrypt(String id, Data data) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key);
            cipher.updateAAD(id.getBytes(UTF_8));
            byte[] bytes = cipher.doFinal(JSON.writeValueAsBytes(data));
            return Base64.getEncoder().encodeToString(ByteBuffer.allocate(12 + bytes.length)
                    .put(cipher.getIV()).put(bytes).array());
        } catch (Exception ex) { throw new IllegalStateException("Cannot save OAuth authorization"); }
    }

    private Data decrypt(String id, String payload) {
        try {
            byte[] bytes = Base64.getDecoder().decode(payload);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, bytes, 0, 12));
            cipher.updateAAD(id.getBytes(UTF_8));
            return JSON.readValue(cipher.doFinal(bytes, 12, bytes.length - 12), Data.class);
        } catch (Exception ex) { throw new IllegalStateException("Cannot load OAuth authorization"); }
    }

    @Override @Transactional
    public void save(OAuth2Authorization auth) {
        String id = auth.getId();
        var code = auth.getToken(OAuth2AuthorizationCode.class);
        var access = auth.getAccessToken();
        var refresh = auth.getRefreshToken();
        if (access == null && code.isInvalidated() || access != null && access.isInvalidated()
                || refresh != null && refresh.isInvalidated()) {
            remove(auth);
            return;
        }
        OAuth2AuthorizationRequest request = auth.getAttribute(OAuth2AuthorizationRequest.class.getName());
        var data = new Data(request.getRedirectUri(), request.getAdditionalParameters().get("code_challenge").toString(),
                Token.of(code), Token.of(access), Token.of(refresh), access == null ? Set.of() : access.getToken().getScopes());
        String payload = encrypt(id, data);
        if (access == null) {
            db.update("delete from mcp_grant where expires_at<=?", now());
            db.update("insert into mcp_grant(id,owner_id,client_id,scopes,expires_at,code_hash,payload) values(?,?,?,?,?,?,?)",
                    id, Long.parseLong(auth.getPrincipalName()), auth.getRegisteredClientId(),
                    String.join(" ", auth.getAuthorizedScopes()), data.code.expires, hash(data.code.value), payload);
        } else {
            db.update("insert into mcp_used_refresh(digest,grant_id) select refresh_hash,id from mcp_grant where id=? and refresh_hash is not null", id);
            int changed = db.update("update mcp_grant set access_hash=?,refresh_hash=?,expires_at=?,payload=? where id=?",
                    hash(data.access.value), refresh == null ? null : hash(data.refresh.value),
                    refresh == null ? data.access.expires : data.refresh.expires, payload, id);
            if (changed != 1) throw new OAuth2AuthenticationException("invalid_grant");
        }
    }

    @Override public void remove(OAuth2Authorization auth) {
        db.update("delete from mcp_grant where id=?", auth.getId());
    }

    @Override public OAuth2Authorization findById(String id) { return find("id=?", id); }

    @Override public OAuth2Authorization findByToken(String token, OAuth2TokenType type) {
        String digest = hash(token);
        if (OAuth2TokenType.REFRESH_TOKEN.equals(type)) {
            var grant = find("refresh_hash=? for update", digest);
            if (grant == null) {
                db.update("delete from mcp_grant where id in (select grant_id from mcp_used_refresh where digest=?)", digest);
            }
            return grant;
        }
        if (type != null && "code".equals(type.getValue())) return find("code_hash=? for update", digest);
        if (OAuth2TokenType.ACCESS_TOKEN.equals(type)) return find("access_hash=?", digest);
        return find("(access_hash=? or refresh_hash=? or code_hash=?) for update", digest, digest, digest);
    }

    private OAuth2Authorization find(String where, Object... args) {
        if (key == null) return null;
        return db.query("select * from mcp_grant where expires_at>" + now() + " and " + where, (rs, i) -> {
            String id = rs.getString("id"), owner = rs.getString("owner_id");
            if (!allowsOAuth(rs.getLong("owner_id"))) return null;
            var client = clients.findById(rs.getString("client_id"));
            if (client == null) return null;
            var d = decrypt(id, rs.getString("payload"));
            if (!client.getRedirectUris().contains(d.redirect)) return null;
            Set<String> scopes = Set.of(rs.getString("scopes").split(" "));
            var req = OAuth2AuthorizationRequest.authorizationCode().authorizationUri(McpOAuthConfig.ISS + "/oauth2/authorize")
                    .clientId(client.getClientId()).redirectUri(d.redirect).scopes(scopes)
                    .additionalParameters(Map.of("code_challenge", d.challenge, "code_challenge_method", "S256",
                            "resource", McpOAuthConfig.RESOURCE)).build();
            var code = new OAuth2AuthorizationCode(d.code.value, d.code.start(), d.code.end());
            var builder = OAuth2Authorization.withRegisteredClient(client).id(id).principalName(owner)
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE).authorizedScopes(scopes)
                    .attribute(OAuth2AuthorizationRequest.class.getName(), req)
                    .attribute(Principal.class.getName(), UsernamePasswordAuthenticationToken.authenticated(owner, null, List.of()))
                    .token(code);
            if (d.access != null) {
                builder.invalidate(code).accessToken(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER,
                        d.access.value, d.access.start(), d.access.end(), d.scopes));
            }
            if (d.refresh != null) builder.refreshToken(new OAuth2RefreshToken(d.refresh.value, d.refresh.start(), d.refresh.end()));
            return builder.build();
        }, args).stream().filter(Objects::nonNull).findFirst().orElse(null);
    }

    @Override public List<Grant> list(long userId) {
        return db.query("select g.id,client_id,name,scopes from mcp_grant g join mcp_client c on g.client_id=c.id where owner_id=? and expires_at>? and access_hash is not null",
                (rs, i) -> new Grant(rs.getString(1), rs.getString(2), rs.getString(3), List.of(rs.getString(4).split(" "))), userId, now());
    }

    @Override public boolean revoke(long userId, String id) {
        return db.update("delete from mcp_grant where owner_id=? and id=?", userId, id) == 1;
    }

    @Override public void cancelListProposals(long userId) {
        db.update("update mcp_list_proposal set status='cancelled' where owner_id=? and status='pending'", userId);
    }

    @Override @Transactional public void revokeAll(long userId) {
        db.update("delete from mcp_consent where owner_id=?", userId);
        db.update("delete from mcp_grant where owner_id=?", userId);
    }
}
