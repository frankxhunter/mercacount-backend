package com.mercacount.controllers;

import com.mercacount.models.User;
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
    private int postStatus = 200;

    @BeforeEach
    void setup() throws Exception {
        user.setId(42);
        when(users.get(principal)).thenReturn(user);
        when(tokens.createRefreshToken(user)).thenReturn("isolated-session");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String method = exchange.getRequestMethod();
            requests.add(method + " " + exchange.getRequestURI() + " " + new String(exchange.getRequestBody().readAllBytes()));
            int code = method.equals("POST") ? postStatus : 200;
            if (!("Bearer " + "c".repeat(64)).equals(exchange.getRequestHeaders().getFirst("Authorization"))) code = 401;
            String value = code != 200 ? "private-error" :
                    "{\"active\":" + !method.equals("GET") + ",\"mercacount\":true,\"mercadona\":false," +
                            "\"suffix\":\"bbbbbb\",\"apiKey\":\"" + KEY + "\"}";
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, value.length());
            exchange.getResponseBody().write(value.getBytes());
            exchange.close();
        });
        server.start();
        var service = new McpProfileService(tokens, "c".repeat(64), "http://127.0.0.1:" + server.getAddress().getPort());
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
        mvc.perform(delete(URL + "/key").principal(principal)).andExpect(status().isOk());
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

    @Test void disabledWithoutSecret() {
        var service = new McpProfileService(tokens, "", "https://example.test");
        assertEquals(503, assertThrows(McpProfileService.Failure.class, () -> service.linkMercaCount(user, true)).status);
        verifyNoInteractions(tokens);
    }
}
