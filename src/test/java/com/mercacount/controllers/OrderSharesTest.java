package com.mercacount.controllers;

import com.mercacount.configuration.JwtService;
import com.mercacount.configuration.UserDetailsServiceImpl.AccountDetails;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class OrderSharesTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired JwtService jwt;
    @Autowired UserDetailsService details;
    private String bearer;
    private static final String BASE = "/api/lists/-801/";
    private static final String BODY = """
            {"paidBy":-801,"shippingCents":35,"shippingShares":{"-802":35},
             "lines":[{"itemId":-801,"quantity":2,"shares":{"-801":40,"-802":162}}]}
            """;

    @BeforeEach
    void seed() {
        db.update("""
                insert into users(id,email,role,email_verified) values
                (-801,'share1@example.test','USER',true),(-802,'share2@example.test','USER',true)
                """);
        db.update("insert into shopping_lists(id,name,created_by,created_at) values(-801,'Casa',-801,now())");
        db.update("insert into list_members(list_id,user_id,joined_at) values(-801,-801,now()),(-801,-802,now())");
        db.update("insert into warehouses(id,store,code) values(-801,'mercadona','share')");
        db.update("""
                insert into products(id,warehouse_id,external_id,name,search_name,unit_price_cents,last_synced_at)
                values(-801,-801,'a','Arroz','arroz',101,now())
                """);
        db.update("""
                insert into items(id,list_id,product_id,quantity,kind,recurrence_every,recurrence_unit,state,added_by,created_at)
                values(-801,-801,-801,2,'recurring',1,'week','active',-801,now())
                """);
        db.update("insert into item_participants values(-801,-801)");
        bearer = "Bearer " + jwt.generateAccessToken((AccountDetails) details.loadUserByUsername("share1@example.test"));
    }

    @AfterEach
    void clean() {
        db.update("delete from shopping_lists where id=-801");
        db.update("delete from warehouses where id=-801");
        db.update("delete from users where id in (-801,-802)");
    }

    @Test
    void savesExactAmountsWithoutEditingRecurrence() throws Exception {
        mvc.perform(post(BASE + "orders").header(AUTHORIZATION, bearer).contentType("application/json").content(BODY))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.totalCents").value(237));
        mvc.perform(get(BASE + "orders").header(AUTHORIZATION, bearer))
                .andExpect(jsonPath("$[0].lines[0].shares['-802']").value(162))
                .andExpect(jsonPath("$[0].shippingShares['-802']").value(35));
        mvc.perform(get(BASE + "balances").header(AUTHORIZATION, bearer))
                .andExpect(jsonPath("$[?(@.userId == -802)].balanceCents").value(org.hamcrest.Matchers.contains(-197)));
        assertEquals(java.util.List.of(-801L), db.queryForList("select user_id from item_participants where item_id=-801", Long.class));
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void receiptCorrectionChangesSharesAndOnlyAggregatesTheUnitDifference() throws Exception {
        db.update("delete from receipt_price_stats where store='mercadona'");
        var corrected = BODY.replace("\"quantity\":2", "\"quantity\":2,\"unitPriceCents\":125").replace("162", "210");
        mvc.perform(post(BASE + "orders").header(AUTHORIZATION, bearer).contentType("application/json").content(corrected))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.totalCents").value(285));
        mvc.perform(get(BASE + "balances").header(AUTHORIZATION, bearer))
                .andExpect(jsonPath("$[?(@.userId == -802)].balanceCents").value(org.hamcrest.Matchers.contains(-245)));
        assertEquals(101, db.queryForObject("select unit_price_cents from products where id=-801", Integer.class));
        assertEquals(24, db.queryForObject("select signed_cents from receipt_price_stats where store='mercadona'", Integer.class));
    }

    @Test
    void rejectsInvalidTotalsNegativeAmountsAndNonMembers() throws Exception {
        for (String invalid : java.util.List.of(BODY.replace("162", "161"), BODY.replace("40,", "-1,").replace("162", "203"),
                BODY.replace("-802", "-803"), BODY.replace(":35}", ":36}"))) {
            mvc.perform(post(BASE + "orders").header(AUTHORIZATION, bearer).contentType("application/json").content(invalid))
                    .andExpect(status().isBadRequest());
        }
        assertEquals(0, db.queryForObject("select count(*) from orders where list_id=-801", Integer.class));
    }
}
