package com.mercacount.oauth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mercacount.configuration.JwtAuthenticationFilter;
import com.mercacount.configuration.JwtService;
import com.mercacount.configuration.RateLimitingFilter;
import com.mercacount.configuration.SecurityConfig;
import com.mercacount.models.User;
import com.mercacount.services.CurrentUserService;
import com.mercacount.services.McpGrants;
import com.mercacount.services.McpProfileService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.util.MultiValueMap;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.util.UriComponentsBuilder;

import javax.sql.DataSource;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.Principal;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@SpringJUnitWebConfig
@TestPropertySource(properties = {
        "MCP_OAUTH_ENABLED=true",
        "MCP_OAUTH_PILOT_IDS=1,2",
        "MCP_CART_WRITE_ENABLED=true",
        "MCP_LIST_WRITE_ENABLED=true",
        "MCP_OAUTH_KEY=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        "MCP_INTROSPECTION_SECRET=" + McpOAuthFlowTest.WORKER,
        """
        MCP_OAUTH_CLIENTS=[{"id":"mobile","name":"Mobile","redirectUri":"https://app.example/callback"},\
        {"id":"desktop","name":"Desktop","redirectUri":"https://app.example/callback","secret":"0123456789abcdef0123456789abcdef"}]
        """
})
class McpOAuthFlowTest {
    static final String WORKER = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private static final String SECRET = "0123456789abcdef0123456789abcdef";
    private static final String ISSUER = "https://api.mercacount.app";
    private static final String FRONT = "https://www.mercacount.app";
    private static final String RESOURCE = FRONT + "/mcp";
    private static final String CALLBACK = "https://app.example/callback";
    private static final String VERIFIER = "p".repeat(64);

    @Configuration
    @EnableWebMvc
    @EnableTransactionManagement(proxyTargetClass = true)
    @Import({McpOAuthConfig.class, McpConsent.class, McpAuthorizationStore.class, SecurityConfig.class,
            JwtAuthenticationFilter.class, RateLimitingFilter.class})
    static class Config {
        @Bean ObjectMapper mapper() { return new ObjectMapper().findAndRegisterModules(); }
        @Bean DataSource dataSource() {
            var data = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
            var jdbc = new JdbcTemplate(data);
            jdbc.execute("create table users(id bigint primary key)");
            jdbc.execute("insert into users values (1),(2)");
            new ResourceDatabasePopulator(new ClassPathResource("db/migration/V5__mcp_oauth.sql")).execute(data);
            return data;
        }
        @Bean JdbcTemplate jdbc(DataSource data) { return new JdbcTemplate(data); }
        @Bean DataSourceTransactionManager transactionManager(DataSource data) { return new DataSourceTransactionManager(data); }
        @Bean JwtService jwtService() { return mock(JwtService.class); }
        @Bean UserDetailsService details() { return mock(UserDetailsService.class); }
        @Bean McpProfileService profiles() { return mock(McpProfileService.class); }
        @Bean CurrentUserService users() {
            var users = mock(CurrentUserService.class);
            when(users.get(any())).thenAnswer(invocation -> {
                Principal p = invocation.getArgument(0);
                var user = new User();
                user.setId(switch (p.getName()) { case "alice" -> 1; case "bob" -> 2; default -> 3; });
                user.setEmail(p.getName() + "@example.test");
                return user;
            });
            return users;
        }
    }

    @Autowired WebApplicationContext context;
    @Autowired JdbcTemplate db;
    @Autowired McpGrants grants;
    @Autowired McpProfileService profiles;
    @Autowired ObjectMapper json;
    private MockMvc mvc;

    @BeforeEach void setup() {
        mvc = webAppContextSetup(context).apply(springSecurity()).build();
        grants.revokeAll(1);
        grants.revokeAll(2);
        when(profiles.shopLinked(any())).thenReturn(true);
    }

    private MockHttpServletRequestBuilder authorize(String client, String redirect, String resource) throws Exception {
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(VERIFIER.getBytes(StandardCharsets.US_ASCII)));
        return get("/oauth2/authorize").secure(true).param("response_type", "code").param("state", "preserved")
                .param("client_id", client).param("redirect_uri", redirect).param("resource", resource)
                .param("scope", client.equals("desktop") ? "lists:read offline_access" : "lists:read")
                .param("code_challenge", challenge).param("code_challenge_method", "S256");
    }

    private record Browser(String uri, Cookie[] cookies, String owner) {}

    private Browser start(String client, String owner) throws Exception {
        var response = mvc.perform(authorize(client, CALLBACK, RESOURCE)).andExpect(status().is3xxRedirection())
                .andReturn().getResponse();
        String location = response.getRedirectedUrl();
        assertTrue(location.startsWith(FRONT + "/oauth/consent/"), location);
        String uri = "/api/me/mcp/consent/" + location.substring(location.lastIndexOf('/') + 1);
        var cookies = response.getCookies();
        assertTrue(cookies.length > 0 && cookies[0].isHttpOnly() && cookies[0].getSecure());
        mvc.perform(get(uri).secure(true).cookie(cookies).with(user(owner)).header("Origin", FRONT))
                .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Credentials", "true"))
                .andExpect(jsonPath("$.clientId").value(client));
        return new Browser(uri, cookies, owner);
    }

    private MockHttpServletRequestBuilder decision(Browser b, boolean approved, List<String> scopes) throws Exception {
        return post(b.uri).secure(true).cookie(b.cookies).with(user(b.owner)).header("Origin", FRONT)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("approved", approved, "scopes", scopes)));
    }

    private MultiValueMap<String,String> finish(Browser b, boolean approved, List<String> scopes) throws Exception {
        String url = body(mvc.perform(decision(b, approved, scopes))).path("redirectUrl").asText();
        assertTrue(url.startsWith(CALLBACK + "?"), url);
        var query = UriComponentsBuilder.fromUri(URI.create(url)).build().getQueryParams();
        assertEquals(ISSUER, java.net.URLDecoder.decode(query.getFirst("iss"), StandardCharsets.UTF_8));
        assertEquals("preserved", query.getFirst("state"));
        return query;
    }

    private String code(String client, String owner) throws Exception {
        var scopes = client.equals("desktop") ? List.of("lists:read", "offline_access") : List.of("lists:read");
        return finish(start(client, owner), true, scopes).getFirst("code");
    }

    private MockHttpServletRequestBuilder exchange(String client, String code, String verifier, String resource) {
        var req = post("/oauth2/token").secure(true).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("grant_type", "authorization_code").param("code", code).param("resource", resource)
                .param("redirect_uri", CALLBACK).param("code_verifier", verifier);
        return client.equals("desktop") ? req.with(httpBasic(client, SECRET)) : req.param("client_id", client);
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }

    private JsonNode token(String client, String owner) throws Exception {
        return body(mvc.perform(exchange(client, code(client, owner), VERIFIER, RESOURCE)));
    }

    private JsonNode introspect(String token) throws Exception {
        return body(mvc.perform(post("/oauth2/introspect").secure(true).with(httpBasic("mcp-worker", WORKER))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("token", token)));
    }

    @Test void unlinkedShopIsNeitherOfferedNorGrantedOnBroadRequests() throws Exception {
        when(profiles.shopLinked(any())).thenReturn(false);
        var response = mvc.perform(authorize("mobile", CALLBACK, RESOURCE)
                .with(req -> { req.setParameter("scope", "lists:read lists:write cart:read cart:write"); return req; }))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse();
        String uri = response.getRedirectedUrl().replace(FRONT + "/oauth/", "/api/me/mcp/");
        var cookies = response.getCookies();
        mvc.perform(get(uri).secure(true).cookie(cookies).with(user("alice")).header("Origin", FRONT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scopes", org.hamcrest.Matchers.containsInAnyOrder("lists:read", "lists:write")));
        mvc.perform(decision(new Browser(uri, cookies, "alice"), true, List.of("lists:read", "cart:read")))
                .andExpect(status().isBadRequest());
    }

    @Test void defaultScopesAllowListChangesButNotCartAccess() throws Exception {
        var response = mvc.perform(authorize("mobile", CALLBACK, RESOURCE)
                .with(req -> { req.removeParameter("scope"); return req; }))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse();
        String uri = response.getRedirectedUrl().replace(FRONT + "/oauth/", "/api/me/mcp/");
        var cookies = response.getCookies();
        mvc.perform(get(uri).secure(true).cookie(cookies).with(user("alice")).header("Origin", FRONT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scopes", org.hamcrest.Matchers.containsInAnyOrder("lists:read", "lists:write")));
        var readOnly = start("mobile", "alice");
        mvc.perform(decision(readOnly, true, List.of("lists:read", "lists:write")))
                .andExpect(status().isBadRequest());
    }

    @Test void listWriteRequiresListReadAtBothSteps() throws Exception {
        mvc.perform(authorize("mobile", CALLBACK, RESOURCE)
                .with(req -> { req.setParameter("scope", "cart:read lists:write"); return req; }))
                .andExpect(status().isBadRequest());
        var response = mvc.perform(authorize("mobile", CALLBACK, RESOURCE)
                .with(req -> { req.setParameter("scope", "lists:read cart:read lists:write"); return req; }))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse();
        String uri = response.getRedirectedUrl().replace(FRONT + "/oauth/", "/api/me/mcp/");
        var cookies = response.getCookies();
        mvc.perform(get(uri).secure(true).cookie(cookies).with(user("alice")).header("Origin", FRONT))
                .andExpect(status().isOk());
        mvc.perform(decision(new Browser(uri, cookies, "alice"), true, List.of("cart:read", "lists:write")))
                .andExpect(status().isBadRequest());
        assertTrue(grants.list(1).isEmpty());
    }

    @Test void pilotAndWritePermissionsAreCheckedBySpring() throws Exception {
        var response = mvc.perform(authorize("mobile", CALLBACK, RESOURCE)
                .with(req -> { req.setParameter("scope", "lists:read cart:read cart:write"); return req; }))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse();
        String uri = response.getRedirectedUrl().replace(FRONT + "/oauth/", "/api/me/mcp/");
        var cookies = response.getCookies();
        mvc.perform(get(uri).secure(true).cookie(cookies).with(user("outside")).header("Origin", FRONT))
                .andExpect(status().isForbidden());
        mvc.perform(get(uri).secure(true).cookie(cookies).with(user("alice")).header("Origin", FRONT))
                .andExpect(status().isOk());
        mvc.perform(decision(new Browser(uri, cookies, "alice"), true, List.of("lists:read", "cart:write")))
                .andExpect(status().isBadRequest());
        assertTrue(grants.list(1).isEmpty());
    }

    @Test void pilotSelection() {
        var pilot = new McpAuthorizationStore(db, "a".repeat(64),
                context.getBean(org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository.class),
                true, "1, 3");
        assertTrue(pilot.allowsOAuth(1));
        assertFalse(pilot.allowsOAuth(2));
    }

    @Test void metadataAndCancellation() throws Exception {
        mvc.perform(get("/.well-known/oauth-authorization-server").secure(true)).andExpect(status().isOk())
                .andExpect(jsonPath("$.issuer").value(ISSUER))
                .andExpect(jsonPath("$.authorization_response_iss_parameter_supported").value(true))
                .andExpect(jsonPath("$.registration_endpoint").doesNotExist());
        Browser browser = start("mobile", "alice");
        var denied = finish(browser, false, List.of());
        assertEquals("access_denied", denied.getFirst("error"));
        assertFalse(denied.containsKey("code"));
        mvc.perform(decision(browser, true, List.of("lists:read"))).andExpect(status().is4xxClientError());
        assertTrue(grants.list(1).isEmpty());
    }

    @Test void browserUserAndExpiryAreBound() throws Exception {
        Browser b = start("mobile", "alice");
        mvc.perform(get(b.uri).with(user("alice")).header("Origin", FRONT)).andExpect(status().is4xxClientError());
        mvc.perform(decision(new Browser(b.uri, b.cookies, "bob"), true, List.of("lists:read")))
                .andExpect(status().is4xxClientError());
        var next = start("mobile", "alice");
        db.update("update mcp_consent set expires_at=0");
        mvc.perform(decision(next, true, List.of("lists:read"))).andExpect(status().is4xxClientError());
    }

    @Test void exactCallbackPkceResourceAndSingleUse() throws Exception {
        mvc.perform(authorize("mobile", CALLBACK + "/other", RESOURCE)).andExpect(status().is4xxClientError());
        mvc.perform(authorize("mobile", CALLBACK, RESOURCE + "/")).andExpect(status().is4xxClientError());
        mvc.perform(exchange("mobile", code("mobile", "alice"), "x".repeat(64), RESOURCE))
                .andExpect(status().is4xxClientError());
        mvc.perform(exchange("mobile", code("mobile", "alice"), VERIFIER, RESOURCE + "/"))
                .andExpect(status().is4xxClientError());
        String code = code("mobile", "alice");
        var result = body(mvc.perform(exchange("mobile", code, VERIFIER, RESOURCE)));
        assertFalse(result.path("refresh_token").asText().isBlank());
        assertTrue(result.path("expires_in").asInt() > 0 && result.path("expires_in").asInt() <= 600);
        mvc.perform(exchange("mobile", code, VERIFIER, RESOURCE)).andExpect(status().is4xxClientError());
    }

    @Test void twoOwnersAndTwoClientsRevokedIndependently() throws Exception {
        String a = token("mobile", "alice").get("access_token").asText();
        String b = token("desktop", "alice").get("access_token").asText();
        String c = token("mobile", "bob").get("access_token").asText();
        String d = token("desktop", "bob").get("access_token").asText();
        JsonNode claims = introspect(a);
        assertEquals("1", claims.path("sub").asText());
        assertTrue(claims.path("sub").isTextual());
        assertEquals(RESOURCE, claims.path("aud").path(0).asText());
        assertEquals("Bearer", claims.path("token_type").asText());
        assertEquals(ISSUER, claims.path("iss").asText());
        assertEquals("mobile", claims.path("client_id").asText());
        assertEquals("lists:read", claims.path("scope").asText());
        String id = claims.path("authorization_id").asText();
        assertFalse(id.isEmpty());
        assertEquals(2, grants.list(1).size());
        assertFalse(grants.revoke(2, id));
        assertTrue(grants.revoke(1, id));
        assertFalse(introspect(a).path("active").asBoolean());
        for (String token : List.of(b, c, d)) assertTrue(introspect(token).path("active").asBoolean());
        grants.revokeAll(1);
        assertFalse(introspect(b).path("active").asBoolean());
        assertEquals("2", introspect(c).path("sub").asText());
    }

    private MockHttpServletRequestBuilder publicRefresh(String client, String token) {
        return post("/oauth2/token").secure(true).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("grant_type", "refresh_token").param("client_id", client)
                .param("refresh_token", token);
    }

    @Test void publicSessionRotatesForNinetyDaysWithoutChangingPermissions() throws Exception {
        var initial = token("mobile", "alice");
        String first = initial.get("refresh_token").asText();
        String access = initial.get("access_token").asText();
        String id = introspect(access).get("authorization_id").asText();
        long expiry = db.queryForObject("select expires_at from mcp_grant where id=?", Long.class, id);
        assertTrue(expiry >= McpAuthorizationStore.now() + 90L * 86400 - 5);
        mvc.perform(publicRefresh("desktop", first)).andExpect(status().is4xxClientError());
        mvc.perform(publicRefresh("mobile", first).param("scope", "lists:write")).andExpect(status().is4xxClientError());
        mvc.perform(publicRefresh("mobile", first).param("resource", "other")).andExpect(status().is4xxClientError());
        var next = body(mvc.perform(publicRefresh("mobile", first)));
        assertNotEquals(first, next.get("refresh_token").asText());
        assertFalse(introspect(access).get("active").asBoolean());
        var claims = introspect(next.get("access_token").asText());
        assertEquals(id, claims.get("authorization_id").asText());
        assertEquals("lists:read", claims.get("scope").asText());
        mvc.perform(publicRefresh("mobile", first)).andExpect(status().is4xxClientError());
        mvc.perform(publicRefresh("mobile", next.get("refresh_token").asText())).andExpect(status().is4xxClientError());
    }

    private ResultActions refresh(String token) throws Exception {
        return mvc.perform(post("/oauth2/token").secure(true).with(httpBasic("desktop", SECRET))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("grant_type", "refresh_token")
                .param("refresh_token", token).param("resource", RESOURCE));
    }

    @Test void rotatingRefreshFailsClosedOnReuse() throws Exception {
        String first = token("desktop", "alice").get("refresh_token").asText();
        var result = body(refresh(first));
        String second = result.get("refresh_token").asText();
        assertNotEquals(first, second);
        refresh(first).andExpect(status().is4xxClientError());
        assertFalse(introspect(result.get("access_token").asText()).path("active").asBoolean());
        refresh(second).andExpect(status().is4xxClientError());
    }

    @Test void tokenRevocationAndExpiredGrant() throws Exception {
        String access = token("desktop", "bob").get("access_token").asText();
        mvc.perform(post("/oauth2/revoke").secure(true).with(httpBasic("desktop", SECRET))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("token", access)).andExpect(status().isOk());
        assertFalse(introspect(access).path("active").asBoolean());
        String expired = token("mobile", "alice").get("access_token").asText();
        db.update("update mcp_grant set expires_at=0");
        assertFalse(introspect(expired).path("active").asBoolean());
    }
}
