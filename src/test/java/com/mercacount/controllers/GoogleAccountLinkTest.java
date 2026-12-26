package com.mercacount.controllers;

import com.mercacount.configuration.JwtService;
import com.mercacount.configuration.UserDetailsServiceImpl.AccountDetails;
import com.mercacount.models.User;
import com.mercacount.services.EmailService;
import com.mercacount.services.GoogleTokenVerifier;
import com.mercacount.services.GoogleTokenVerifier.Identity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class GoogleAccountLinkTest {
    private static final String EMAIL = "google-link-test@gmail.com";
    private static final String PASSWORD = "ExamplePass!12";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired PasswordEncoder passwords;
    @Autowired JwtService jwt;
    @Autowired UserDetailsService details;
    @MockitoBean GoogleTokenVerifier verifier;
    @MockitoBean EmailService email;

    @AfterEach
    void clean() {
        db.update("delete from users where email in (?, ?, ?)", EMAIL, "legacy-google@example.test", "google-external@example.test");
    }

    @Test
    void existingAccountRequiresPasswordAndKeepsItsIdWhenGoogleEmailChanges() throws Exception {
        long id = seed(EMAIL, true, passwords.encode(PASSWORD));
        when(verifier.verify("same-email")).thenReturn(new Identity("google-sub-1", EMAIL, true));
        when(verifier.verify("different-email")).thenReturn(new Identity("google-sub-2", "other@example.test", false));
        google("same-email", null).andExpect(status().isForbidden()).andExpect(content().string("GOOGLE_LINK_REQUIRED"));
        assertNull(subject(id));
        link(EMAIL, "same-email", "incorrect").andExpect(status().isForbidden());
        link(EMAIL, "different-email", PASSWORD).andExpect(status().isForbidden()).andExpect(content().string("GOOGLE_EMAIL_MISMATCH"));
        link(EMAIL, "same-email", PASSWORD).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.googleLinked").value(true));
        when(verifier.verify("changed-email")).thenReturn(new Identity("google-sub-1", "moved@example.test", false));
        google("changed-email", null).andExpect(status().isOk()).andExpect(jsonPath("$.email").value(EMAIL));
        assertEquals("google-sub-1", subject(id));
    }

    @Test
    void authoritativeGoogleCanRegisterButExternalEmailMustBeConfirmedFirst() throws Exception {
        when(verifier.verify("external")).thenReturn(new Identity("external-sub", "google-external@example.test", false));
        google("external", null).andExpect(status().isForbidden())
                .andExpect(content().string("GOOGLE_EMAIL_CONFIRMATION_REQUIRED"));
        assertEquals(0, db.queryForObject("select count(*) from users where google_subject = 'external-sub'", Integer.class));

        when(verifier.verify("gmail")).thenReturn(new Identity("gmail-sub", EMAIL, true));
        google("gmail", null).andExpect(status().isOk()).andExpect(jsonPath("$.email").value(EMAIL));
        google("gmail", null).andExpect(status().isOk());
        assertEquals(1, db.queryForObject("select count(*) from users where google_subject = 'gmail-sub'", Integer.class));
    }

    @Test
    void pendingPasswordAccountIsNotActivatedByGoogle() throws Exception {
        long id = seed(EMAIL, false, passwords.encode(PASSWORD));
        when(verifier.verify("pending")).thenReturn(new Identity("pending-sub", EMAIL, true));
        google("pending", null).andExpect(status().isForbidden()).andExpect(content().string("GOOGLE_LINK_REQUIRED"));
        assertNull(subject(id));
        assertEquals(false, db.queryForObject("select email_verified from users where id = ?", Boolean.class, id));
    }

    @Test
    void legacyRecoveryRequiresTheEmailCodeAndTheSameGoogleIdentity() throws Exception {
        String legacy = "legacy-google@example.test";
        long id = seed(legacy, true, null);
        when(verifier.verify("legacy")).thenReturn(new Identity("legacy-sub", legacy, false));
        when(verifier.verify("different")).thenReturn(new Identity("another-sub", legacy, false));
        google("legacy", null).andExpect(status().isConflict()).andExpect(content().string("GOOGLE_RECOVERY_REQUIRED"));
        google("legacy", null).andExpect(status().isConflict());
        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        verify(email).sendGoogleRecovery(any(User.class), code.capture());
        assertNull(subject(id));
        google("different", code.getValue()).andExpect(status().isForbidden());
        google("legacy", "bad-code").andExpect(status().isForbidden());
        google("legacy", code.getValue()).andExpect(status().isOk()).andExpect(jsonPath("$.email").value(legacy));
        google("legacy", code.getValue()).andExpect(status().isForbidden());
        google("legacy", null).andExpect(status().isOk());
        assertEquals("legacy-sub", subject(id));
    }

    @Test
    void expiredRecoveryCodeCannotLinkAnAccount() throws Exception {
        String legacy = "legacy-google@example.test";
        long id = seed(legacy, true, null);
        when(verifier.verify("expired")).thenReturn(new Identity("expired-sub", legacy, false));
        google("expired", null).andExpect(status().isConflict());
        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        verify(email).sendGoogleRecovery(any(User.class), code.capture());
        db.update("update google_account_recovery set expires_at = now() where user_id = ?", id);
        google("expired", code.getValue()).andExpect(status().isForbidden()).andExpect(content().string("GOOGLE_RECOVERY_INVALID"));
        assertNull(subject(id));
    }

    @Test
    void concurrentGoogleRegistrationCreatesOneAccount() throws Exception {
        when(verifier.verify("concurrent")).thenReturn(new Identity("concurrent-sub", EMAIL, true));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> google("concurrent", null).andExpect(status().isOk()));
            var second = pool.submit(() -> google("concurrent", null).andExpect(status().isOk()));
            first.get();
            second.get();
        }
        assertEquals(1, db.queryForObject("select count(*) from users where google_subject = 'concurrent-sub'", Integer.class));
    }

    private long seed(String address, boolean verified, String password) {
        return db.queryForObject("""
                insert into users(email, role, email_verified, password)
                values (?, 'USER', ?, ?) returning id
                """, Long.class, address, verified, password);
    }

    private String subject(long id) {
        return db.queryForObject("select google_subject from users where id = ?", String.class, id);
    }

    private ResultActions google(String token, String code) throws Exception {
        String body = code == null ? "{\"token\":\"%s\"}".formatted(token)
                : "{\"token\":\"%s\",\"recoveryCode\":\"%s\"}".formatted(token, code);
        return mvc.perform(post("/api/auth/google").contentType("application/json").content(body));
    }

    private ResultActions link(String address, String token, String password) throws Exception {
        var user = (AccountDetails) details.loadUserByUsername(address);
        return mvc.perform(post("/api/me/google").header(AUTHORIZATION, "Bearer " + jwt.generateAccessToken(user))
                .contentType("application/json").content("{\"token\":\"%s\",\"password\":\"%s\"}".formatted(token, password)));
    }
}
