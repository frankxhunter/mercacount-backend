package com.mercacount.controllers;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mercacount.configuration.JwtService;
import com.mercacount.configuration.UserDetailsServiceImpl.AccountDetails;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import javax.sql.DataSource;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class ListEmojiTest {
    private static final String OWNER = "emoji-owner@example.test";
    private static final String MEMBER = "emoji-member@example.test";
    private static final String OUTSIDER = "emoji-outsider@example.test";
    private static final String EXISTING = "/api/lists/-913";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired DataSource dataSource;
    @Autowired JwtService jwt;
    @Autowired UserDetailsService details;

    @BeforeEach
    void seed() {
        db.update("""
                insert into users(id, email, role, email_verified, postal_code)
                values (-913, ?, 'USER', true, '16002'), (-914, ?, 'USER', true, '16002'), (-915, ?, 'USER', true, '16002')
                """, OWNER, MEMBER, OUTSIDER);
        db.update("""
                insert into shopping_lists(id, name, created_by, created_at)
                values (-913, 'Lista anterior', -913, now())
                """);
        db.update("""
                insert into list_members(list_id, user_id, joined_at)
                values (-913, -913, now()), (-913, -914, now())
                """);
    }

    @AfterEach
    void clean() {
        db.update("delete from shopping_lists where created_by in (-913, -914)");
        db.update("delete from users where id in (-913, -914, -915)");
    }

    @Test
    void migrationAssignsEmojisWithoutOverwritingManualChoicesOrRepeatingSharedIcons() {
        var config = Flyway.configure().dataSource(dataSource).schemas("list_emoji_upgrade_test").cleanDisabled(false);
        var previous = config.target("13").load();
        try {
            previous.migrate();
            db.update("""
                    insert into list_emoji_upgrade_test.users(id, email, role) values
                    (1, 'emoji-upgrade-a@example.test', 'USER'), (2, 'emoji-upgrade-b@example.test', 'USER')
                    """);
            db.update("""
                    insert into list_emoji_upgrade_test.shopping_lists(id, name, created_by, created_at, emoji) values
                    (11, 'Elección manual', 2, '2026-01-01', '🍕'),
                    (12, 'Pizza compartida', 1, '2026-01-02', null),
                    (13, 'Pizza personal', 1, '2026-01-03', null),
                    (14, 'Acampada', 1, '2026-01-04', null)
                    """);
            db.update("""
                    insert into list_emoji_upgrade_test.list_members(list_id, user_id, joined_at) values
                    (11, 2, now()), (12, 1, now()), (12, 2, now()), (13, 1, now()), (14, 1, now())
                    """);

            config.target("15").load().migrate();

            assertEquals(List.of("🍕", "🛒", "🍕", "🏕️"), db.queryForList(
                    "select emoji from list_emoji_upgrade_test.shopping_lists order by id", String.class));
            assertEquals(5, db.queryForObject("select count(*) from list_emoji_upgrade_test.list_members", Integer.class));
        } finally {
            previous.clean();
        }
    }

    @Test
    void picksAnEmojiFromTheNameOrUsesTheChosenOne() throws Exception {
        mvc.perform(post("/api/lists").header(AUTHORIZATION, bearer(OWNER)).contentType(APPLICATION_JSON)
                        .content("""
                                {"name":"CAFÉ del domingo","defaultStore":"both"}
                                """))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.emoji").value("☕"));

        mvc.perform(post("/api/lists").header(AUTHORIZATION, bearer(OWNER)).contentType(APPLICATION_JSON)
                        .content("""
                                {"name":"Pizza","emoji":"🏖️"}
                                """))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.emoji").value("🏖️"));

        mvc.perform(post("/api/lists").header(AUTHORIZATION, bearer(OWNER)).contentType(APPLICATION_JSON)
                        .content("""
                                {"name":"Variado"}
                                """))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.emoji").value("🛒"));
    }

    @Test
    void aMemberCanUpdateAnExistingListAndOtherMembersSeeTheSavedEmoji() throws Exception {
        var owner = bearer(OWNER);
        var member = bearer(MEMBER);
        mvc.perform(get(EXISTING).header(AUTHORIZATION, owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.emoji").value(nullValue()));
        mvc.perform(patch(EXISTING).header(AUTHORIZATION, bearer(OUTSIDER)).contentType(APPLICATION_JSON)
                        .content("{\"emoji\":\"🍕\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(patch(EXISTING).header(AUTHORIZATION, member).contentType(APPLICATION_JSON)
                        .content("{\"emoji\":\"texto\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(patch(EXISTING).header(AUTHORIZATION, member).contentType(APPLICATION_JSON)
                        .content("{\"emoji\":\"🐾\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.emoji").value("🐾"));
        mvc.perform(patch(EXISTING).header(AUTHORIZATION, owner).contentType(APPLICATION_JSON)
                        .content("{\"name\":\"Cambio de nombre\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.emoji").value("🐾"));
        mvc.perform(get("/api/lists").header(AUTHORIZATION, owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].emoji").value("🐾"));
    }

    @Test
    void previewsTheSameAvailableEmojiAsCreationWithoutSavingAList() throws Exception {
        db.update("update shopping_lists set emoji = '🍕' where id = -913");
        var member = bearer(MEMBER);
        var request = post("/api/lists/emoji-suggestion").contentType(APPLICATION_JSON)
                .content("""
                        {"name":"Pizza y pasta"}
                        """);
        mvc.perform(request).andExpect(status().isForbidden());
        mvc.perform(request.header(AUTHORIZATION, member))
                .andExpect(status().isOk()).andExpect(jsonPath("$.emoji").value("🍝"));
        mvc.perform(get("/api/lists").header(AUTHORIZATION, member))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        automaticList(MEMBER, "Pizza y pasta").andExpect(jsonPath("$.emoji").value("🍝"));
    }

    @Test
    void skipsEmojisInSharedListsAndIgnoresListsOutsideTheAccount() throws Exception {
        db.update("update shopping_lists set emoji = '🍕' where id = -913");
        automaticList(OWNER, "Compra").andExpect(jsonPath("$.emoji").value("🛒"));

        automaticList(MEMBER, "Pizza").andExpect(jsonPath("$.emoji").value("🛒"));
        automaticList(MEMBER, "Pizza y pasta").andExpect(jsonPath("$.emoji").value("🍝"));
        automaticList(OWNER, "Otra pizza").andExpect(jsonPath("$.emoji").value("🧺"));

        mvc.perform(post("/api/lists").header(AUTHORIZATION, bearer(OWNER)).contentType(APPLICATION_JSON)
                        .content("""
                                {"name":"Pizza con amigos","emoji":"🍕"}
                                """))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.emoji").value("🍕"));
    }

    @Test
    void suggestsFamilyAndCampingAndSavesAnEmojiFromTheExpandedPicker() throws Exception {
        automaticList(OWNER, "Compra en familia").andExpect(jsonPath("$.emoji").value("👪"));
        automaticList(OWNER, "Acampada familiar").andExpect(jsonPath("$.emoji").value("🏕️"));
        mvc.perform(post("/api/lists").header(AUTHORIZATION, bearer(OWNER)).contentType(APPLICATION_JSON)
                        .content("""
                                {"name":"Recados","emoji":"⛰️"}
                                """))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.emoji").value("⛰️"));
    }

    @Test
    void leavesTheEmojiEmptyAfterAllChoicesAreInUse() throws Exception {
        Set<String> emojis = new HashSet<>();
        for (int i = 0; i < 30; i++) {
            String emoji = readEmoji(automaticList(OWNER, "Compra"));
            assertNotNull(emoji);
            assertTrue(emojis.add(emoji));
        }
        automaticList(OWNER, "Compra").andExpect(jsonPath("$.emoji").value(nullValue()));
    }

    @Test
    void concurrentCreationsForTheSameAccountChooseDifferentEmojis() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var first = pool.submit(() -> {
                start.await();
                return readEmoji(automaticList(OWNER, "Pizza del viernes"));
            });
            var second = pool.submit(() -> {
                start.await();
                return readEmoji(automaticList(OWNER, "Pizza del sábado"));
            });
            start.countDown();
            assertEquals(Set.of("🍕", "🛒"), Set.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)));
        }
    }

    private ResultActions automaticList(String email, String name) throws Exception {
        return mvc.perform(post("/api/lists").header(AUTHORIZATION, bearer(email)).contentType(APPLICATION_JSON)
                        .content(json.createObjectNode().put("name", name).toString()))
                .andExpect(status().isCreated());
    }

    private String readEmoji(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray()).get("emoji").textValue();
    }

    private String bearer(String email) {
        return "Bearer " + jwt.generateAccessToken((AccountDetails) details.loadUserByUsername(email));
    }
}
