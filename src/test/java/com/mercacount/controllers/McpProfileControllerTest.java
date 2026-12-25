package com.mercacount.controllers;

import com.mercacount.models.User;
import com.mercacount.services.McpGrants;
import com.mercacount.services.CurrentUserService;
import com.mercacount.services.McpProfileService;
import com.mercacount.services.RefreshTokenService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.InetSocketAddress;
import java.security.Principal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class McpProfileControllerTest {
    private static final String URL = "/api/me/mcp";
    private static final String KEY = "mc_" + "a".repeat(64) + "_" + "b".repeat(64);
    private final Principal principal = () -> "alice@example.test";
    private final RefreshTokenService tokens = mock(RefreshTokenService.class);
    private final CurrentUserService users = mock(CurrentUserService.class);
    private final List<String> requests = new ArrayList<>();
    private final User user = new User();
    private HttpServer server;
    private MockMvc mvc;
    private static final String ID = "77309df1-213a-4442-9f22-d57db76be70d";
    private final McpGrants grants = mock(McpGrants.class);
    private boolean linked;
    private boolean profileDeleted;
    private String precondition;
    private int postStatus = 200;

    @BeforeEach
    void setup() throws Exception {
        user.setId(42);
        when(users.get(principal)).thenReturn(user);
        when(tokens.createMcpRefreshToken(user)).thenReturn("isolated-session");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String method = exchange.getRequestMethod();
            precondition = exchange.getRequestHeaders().getFirst("If-None-Match");
            requests.add(method + " " + exchange.getRequestURI() + " " + new String(exchange.getRequestBody().readAllBytes()));
            int code = method.equals("POST") ? postStatus : 200;
            if (!("Bearer " + "c".repeat(64)).equals(exchange.getRequestHeaders().getFirst("Authorization"))) code = 401;
            String value = code != 200 ? "private-error" :
                    "{\"active\":" + !method.equals("GET") + ",\"mercacount\":true,\"mercadona\":false," +
                            "\"suffix\":\"bbbbbb\",\"apiKey\":\"" + KEY + "\"}";
            if (method.equals("GET") && !linked) value = value.replace("mercacount\":true", "mercacount\":false");
            if (profileDeleted && method.equals("DELETE") && exchange.getRequestURI().getPath().equals("/profiles/42"))
                value = "{\"active\":false,\"mercacount\":false,\"mercadona\":false}";
            if (exchange.getRequestURI().getPath().endsWith("/proposals/" + ID)) value = method.equals("POST")
                    ? "{\"ok\":true}" : "{\"previewId\":\"" + ID + "\",\"changes\":[],\"covered\":[],\"skipped\":[],\"apiKey\":\"secret\"}";
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, value.length());
            exchange.getResponseBody().write(value.getBytes());
            exchange.close();
        });
        server.start();
        when(grants.allowsOAuth(42)).thenReturn(true);
        var service = new McpProfileService(grants, true, tokens, "c".repeat(64), "http://127.0.0.1:" + server.getAddress().getPort());
        mvc = MockMvcBuilders.standaloneSetup(new McpProfileController(users, service)).build();
    }

    @AfterEach void stop() { server.stop(0); }

    @Test void onlyPrincipalDeterminesOwnerAndOnlyCreationReturnsKey() throws Exception {
        mvc.perform(post(URL + "/key").principal(principal).contentType("application/json")
                .content("{\"userId\":123,\"refreshToken\":\"browser\"}"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.apiKey").value(KEY));
        mvc.perform(get(URL).principal(principal)).andExpect(status().isOk()).andExpect(jsonPath("$.apiKey").doesNotExist());
        mvc.perform(put(URL + "/mercadona").principal(principal).contentType("application/json")
                .content("{\"refreshToken\":\"shop\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.apiKey").doesNotExist());
        mvc.perform(delete(URL + "/mercadona").principal(principal)).andExpect(status().isOk());
        mvc.perform(delete(URL + "/mercacount").principal(principal)).andExpect(status().isOk());
        mvc.perform(delete(URL + "/key").principal(principal)).andExpect(status().isConflict());
        mvc.perform(delete(URL + "/key?onlyKey=true").principal(principal)).andExpect(status().isOk());
        assertEquals(List.of("GET /profiles/42 ", "POST /profiles/42/key {\"refreshToken\":\"isolated-session\"}",
                "GET /profiles/42 ", "PUT /profiles/42/mercadona {\"refreshToken\":\"shop\"}",
                "DELETE /profiles/42/mercadona ", "DELETE /profiles/42/mercacount ", "DELETE /profiles/42/key "), requests);
    }

    @Test void invalidCredentialsAreNotReflectedOrForwarded() throws Exception {
        for (String invalid : List.of("{\"refreshToken\":\"two words\"}", "{\"refreshToken\":\"secret\"")) {
            mvc.perform(put(URL + "/mercadona").principal(principal).contentType("application/json").content(invalid))
                    .andExpect(status().isBadRequest()).andExpect(content().string(""));
        }
        assertTrue(requests.isEmpty());
        postStatus = 401;
        mvc.perform(post(URL + "/key").principal(principal)).andExpect(status().isBadGateway()).andExpect(content().string(""));
        verify(tokens).revokeRefreshToken("isolated-session");
    }

    @Test void existingSessionIsReusedWithoutIssuingAnotherRefreshToken() throws Exception {
        linked = true;
        mvc.perform(put(URL + "/mercacount").principal(principal)).andExpect(status().isOk());
        mvc.perform(post(URL + "/key").principal(principal)).andExpect(status().isOk());
        assertEquals(List.of("GET /profiles/42 ", "GET /profiles/42 ", "POST /profiles/42/key "), requests);
        verifyNoInteractions(tokens);
    }

    @Test void linkWithoutKeyAndScopeRevocationsToPrincipal() throws Exception {
        when(grants.list(42)).thenReturn(List.of(new McpGrants.Grant(ID, "app", "App", List.of("lists:read"))));
        mvc.perform(put(URL + "/mercacount").principal(principal)).andExpect(status().isOk())
            .andExpect(jsonPath("$.applications[0].scopes[0]").value("lists:read"));
        assertEquals("*", precondition);
        assertEquals("PUT /profiles/42/mercacount {\"refreshToken\":\"isolated-session\"}", requests.get(1));
        mvc.perform(delete(URL + "/applications/" + ID).principal(principal)).andExpect(status().isNotFound());
        assertEquals(2, requests.size());
        when(grants.revoke(42, ID)).thenReturn(true);
        mvc.perform(delete(URL + "/applications/" + ID).principal(principal)).andExpect(status().isOk());
        assertEquals("DELETE /profiles/42/grants/" + ID + " ", requests.get(2));
        mvc.perform(delete(URL).principal(principal)).andExpect(status().isOk());
        verify(grants).revokeAll(42);
        assertEquals("DELETE /profiles/42 ", requests.getLast());
    }

    @Test void previewAndDecisionUseAuthenticatedOwner() throws Exception {
        String path = "/proposals/" + ID;
        mvc.perform(get(URL + path).principal(principal)).andExpect(status().isOk())
            .andExpect(jsonPath("$.apiKey").doesNotExist()).andExpect(jsonPath("$.previewId").value(ID));
        mvc.perform(post(URL + path).principal(principal).contentType("application/json")
            .content("{\"approved\":\"true\"}")).andExpect(status().isBadRequest());
        mvc.perform(post(URL + path).principal(principal).contentType("application/json")
            .content("{\"approved\":true,\"userId\":9}")).andExpect(status().isNoContent());
        assertEquals(List.of("GET /profiles/42" + path + " ", "POST /profiles/42" + path + " {\"approved\":true}"), requests);
    }

    @Test void disabledWithoutSecret() {
        var service = new McpProfileService(grants, false, tokens, "", "https://example.test");
        assertEquals(503, assertThrows(McpProfileService.Failure.class, () -> service.linkMercaCount(user, true)).status);
        verifyNoInteractions(tokens);
    }

    @Test void accountDeletionRequiresConfirmationThatTheWorkerProfileIsEmpty() {
        var service = new McpProfileService(grants, true, tokens, "c".repeat(64), "http://127.0.0.1:" + server.getAddress().getPort());
        assertEquals(502, assertThrows(McpProfileService.Failure.class, () -> service.deleteAccountData(user)).status);
        profileDeleted = true;
        service.deleteAccountData(user);
        assertEquals(List.of("DELETE /profiles/42 ", "DELETE /profiles/42 "), requests);
    }
}
