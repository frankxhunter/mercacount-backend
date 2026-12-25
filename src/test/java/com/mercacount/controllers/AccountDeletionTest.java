package com.mercacount.controllers;

import com.mercacount.configuration.JwtService;
import com.mercacount.configuration.UserDetailsServiceImpl.AccountDetails;
import com.mercacount.repositories.UserRepository;
import com.mercacount.services.McpProfileService;
import com.mercacount.services.RefreshTokenService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class AccountDeletionTest {
    private static final String EMAIL = "delete@example.test";
    private static final String MEMBER = "member@example.test";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired JwtService jwt;
    @Autowired UserDetailsService details;
    @Autowired UserRepository users;
    @Autowired RefreshTokenService tokens;
    @MockitoBean McpProfileService profiles;

    @BeforeEach
    void seed() {
        db.update("""
                insert into users(id, email, role, email_verified, display_name, postal_code, device_token)
                values (-901, ?, 'USER', true, 'Delete me', '08001', 'device-test'),
                       (-902, ?, 'USER', true, 'Member', null, null),
                       (-903, 'later@example.test', 'USER', true, 'Later', null, null)
                """, EMAIL, MEMBER);
        db.update("""
                insert into shopping_lists(id, name, created_by, created_at)
                values (-901, 'Shared', -901, now()), (-902, 'Personal', -901, now())
                """);
        db.update("""
                insert into list_members(list_id, user_id, joined_at) values
                (-901, -901, now() - interval '2 days'), (-901, -902, now() - interval '1 day'),
                (-901, -903, now()), (-902, -901, now())
                """);
        db.update("""
                insert into orders(id, list_id, paid_by, shipping_cents, total_cents, created_at, purchase_date)
                values (-901, -901, -901, 7, 107, now(), current_date)
                """);
        db.update("insert into order_lines(id, order_id, name, quantity, unit_price_cents) values (-901, -901, 'Milk', 1, 100)");
        db.update("insert into order_line_participants(order_line_id, user_id) values (-901, -901), (-901, -902)");
        db.update("insert into balance_payments(list_id, payer_id, recipient_id, amount_cents) values (-901, -902, -901, 10)");
        db.update("insert into invitations(list_id, code, created_by, created_at, expires_at) values (-901, 'DELETE-TEST', -901, now(), now() + interval '1 day')");
        db.update("insert into email_verification_tokens(token, user_id, expires_at) values ('verify-delete-test', -901, now())");
        db.update("insert into mcp_client(id, name, redirect_uri) values ('delete-test', 'Client', 'https://example.test')");
        db.update("""
                insert into mcp_grant(id, owner_id, client_id, scopes, expires_at, code_hash, payload)
                values ('delete-grant', -901, 'delete-test', 'lists:read', 1, 'delete-code', '{}')
                """);
        db.update("""
                insert into mcp_list_proposal(id, owner_id, grant_id, list_id, operation_id, request_data, preview, expires_at, status)
                values ('delete-proposal', -901, 'delete-grant', -901, 'delete-test', '{}', '{}', 9999999999, 'pending')
                """);
        db.update("""
                insert into mcp_grant(id, owner_id, client_id, scopes, expires_at, code_hash, payload)
                values ('member-grant', -902, 'delete-test', 'lists:read', 1, 'member-code', '{}')
                """);
        db.update("""
                insert into mcp_list_proposal(id, owner_id, grant_id, list_id, operation_id, request_data, preview, expires_at, status)
                values ('member-proposal', -902, 'member-grant', -901, 'member-test', '{}',
                    '{"changes":[{"participantIds":[-901,-902],"participants":["Delete me","Member"]}]}', 9999999999, 'pending')
                """);
    }

    @AfterEach
    void clean() {
        db.update("delete from shopping_lists where id in (-901, -902)");
        db.update("delete from users where id in (-901, -902, -903, -904)");
        db.update("delete from mcp_client where id = 'delete-test'");
    }

    @Test
    void deletesOnlyTheAuthenticatedAccountAndPreservesSharedHistory() throws Exception {
        var access = bearer(EMAIL);
        var refresh = tokens.createRefreshToken(users.findById(-901L).orElseThrow());
        var memberAccess = bearer(MEMBER);
        var balances = mvc.perform(get("/api/lists/-901/balances").header(AUTHORIZATION, memberAccess))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        mvc.perform(delete("/api/me")).andExpect(status().isForbidden());
        mvc.perform(delete("/api/me").header(AUTHORIZATION, access).param("id", "-902"))
                .andExpect(status().isNoContent());
        verify(profiles).deleteAccountData(argThat(u -> u.getId() == -901));
        mvc.perform(get("/api/me").header(AUTHORIZATION, access))
                .andExpect(status().isForbidden()).andExpect(content().string(""));
        mvc.perform(get("/api/me").header(AUTHORIZATION, memberAccess)).andExpect(status().isOk());

        assertEquals(-902L, db.queryForObject("select created_by from shopping_lists where id = -901", Long.class));
        assertEquals(0, count("shopping_lists where id = -902"));
        assertEquals(0, count("users where id = -901"));
        assertEquals(0, count("list_members where user_id = -901"));
        assertEquals(0, count("refresh_tokens where user_id = -901"));
        assertEquals(0, count("email_verification_tokens where user_id = -901"));
        assertEquals(0, count("invitations where created_by = -901"));
        assertEquals(0, count("mcp_grant where owner_id = -901"));
        assertEquals(0, count("mcp_list_proposal where owner_id = -901"));
        assertEquals("Antiguo miembro", db.queryForObject("""
                select preview::jsonb #>> '{changes,0,participants,0}' from mcp_list_proposal where id = 'member-proposal'
                """, String.class));
        assertEquals("cancelled", db.queryForObject("select status from mcp_list_proposal where id = 'member-proposal'", String.class));
        mvc.perform(get("/api/lists/-901/orders").header(AUTHORIZATION, memberAccess))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].paidBy").value(-901))
                .andExpect(jsonPath("$[0].lines[0].participantIds.length()").value(2))
                .andExpect(jsonPath("$[0].shippingParticipantIds[0]").value(-901));
        mvc.perform(get("/api/lists/-901/balances").header(AUTHORIZATION, memberAccess))
                .andExpect(status().isOk()).andExpect(content().json(balances));

        db.update("insert into users(id, email, role, email_verified) values (-904, ?, 'USER', true)", EMAIL);
        mvc.perform(get("/api/me").header(AUTHORIZATION, access)).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/refresh").contentType("application/json")
                .content("{\"refreshToken\":\"" + refresh + "\"}")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me").header(AUTHORIZATION, bearer(EMAIL))).andExpect(status().isOk());
    }

    @Test
    void keepsTheAccountAvailableForRetryWhenWorkerCleanupFails() throws Exception {
        doThrow(new McpProfileService.Failure(502)).when(profiles).deleteAccountData(any());
        var authorization = bearer(EMAIL);
        mvc.perform(delete("/api/me").header(AUTHORIZATION, authorization))
                .andExpect(status().isServiceUnavailable());
        mvc.perform(get("/api/me").header(AUTHORIZATION, authorization)).andExpect(status().isOk());
        assertEquals(2, count("list_members where user_id = -901"));
        assertEquals(-901L, db.queryForObject("select created_by from shopping_lists where id = -901", Long.class));
        assertEquals(1, count("mcp_grant where owner_id = -901"));
    }

    private int count(String from) {
        return db.queryForObject("select count(*) from " + from, Integer.class);
    }

    private String bearer(String email) {
        return "Bearer " + jwt.generateAccessToken((AccountDetails) details.loadUserByUsername(email));
    }
}
