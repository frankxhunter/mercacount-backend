package com.mercacount.services;

import com.mercacount.catalog.LidlStores;
import com.mercacount.configuration.JwtService;
import com.mercacount.configuration.UserDetailsServiceImpl.AccountDetails;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.mercacount.catalog.PriceMatcher.Policy;
import com.mercacount.exceptions.BadRequestException;
import com.mercacount.exceptions.ResourceNotFoundException;
import com.mercacount.models.User;
import com.mercacount.repositories.UserRepository;
import com.mercacount.services.ComparisonService.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import jakarta.persistence.EntityManager;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ComparisonServiceTest {
    @Autowired ComparisonService service;
    @Autowired MockMvc mvc;
    @Autowired JwtService jwt;
    @Autowired UserDetailsService details;
    @Autowired JdbcTemplate db;
    @Autowired EntityManager em;
    @Autowired UserRepository users;
    @MockitoBean LidlStores stores;
    private User user;
    private final Options options = new Options(Policy.standard, Map.of());
    private final Map<String,Long> warehouses = Map.of("mercadona", -710L, "lidl", -711L);

    @BeforeEach void seed() {
        when(stores.forPostalCode("16002")).thenReturn(new LidlStores.Store("ES0573","Cuenca","16002"));
        db.update("""
                insert into users(id,email,role,postal_code) values
                (-710,'cmp1@example.test','USER','16002'),(-711,'cmp2@example.test','USER','16002'),
                (-712,'cmp3@example.test','USER','16002')
                """);
        db.update("update users set email_verified=true where id in (-710,-711,-712)");
        user = users.findById(-710L).orElseThrow();
        db.update("insert into shopping_lists(id,name,created_by,created_at) values(-710,'Casa',-710,now())");
        db.update("insert into list_members(list_id,user_id,joined_at) values(-710,-710,now()),(-710,-711,now())");
        db.update("insert into warehouses(id,store,code,last_sync_status,last_sync_finished_at) values(-710,'mercadona','cmp','OK',now()),(-711,'lidl','ES','OK',now())");
        db.update("insert into postal_code_warehouses(store,postal_code,warehouse_id,resolved_at) values('mercadona','16002',-710,now())");
        db.update("""
                insert into products(id,warehouse_id,external_id,name,search_name,packaging,unit_price_cents,image_url,last_synced_at)
                values (71000,-710,'a','Arroz largo Hacendado','arroz','1 kg',150,null,now()),
                       (71001,-711,'b','Arroz largo Campo Largo','arroz','500g',60,'https://mam.cdn.schwarz/m/test',now()),
                       (71002,-710,'c','Fruta','fruta','Pieza',70,null,now()),
                       (71003,-711,'d','Arroz especial','arroz','1kg',160,'https://mam.cdn.schwarz/m/alt',now())
                """);
        db.update("""
                insert into items(id,list_id,product_id,quantity,kind,recurrence_every,recurrence_unit,state,added_by,created_at)
                values (71000,-710,71000,2,'recurring',2,'week','active',-710,now()),
                       (71001,-710,71002,1,'once',null,null,'active',-710,now()),
                       (71002,-710,71000,2,'recurring',1,'month','scheduled',-710,now())
                """);
        db.update("insert into item_participants values(71000,-710),(71000,-711),(71001,-710),(71002,-710)");
    }

    private String bearer(String email) {
        return "Bearer " + jwt.generateAccessToken((AccountDetails) details.loadUserByUsername(email));
    }

    @Test void httpContractAndMembership() throws Exception {
        String path = "/api/lists/-710/comparison";
        var token = bearer(user.getEmail());
        mvc.perform(get(path).header("Authorization", bearer("cmp3@example.test"))).andExpect(status().isNotFound());
        mvc.perform(get(path).header("Authorization", token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.compared").value(1)).andExpect(jsonPath("$.lidlCents").value(240));
        mvc.perform(post(path + "/preview").header("Authorization", token).contentType("application/json")
                .content("{\"policy\":\"standard\",\"choices\":{\"71000\":71003}}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.lidlCents").value(320));
        assertEquals(240, report().lidlCents());
    }

    private Report report() { return service.compare(user, -710L, warehouses, options); }
    private Result apply(Report r, Action action) {
        return service.apply(user, -710L, warehouses, new Apply(options, UUID.fromString(r.revision()), action, Set.of(71000L)));
    }

    @Test void comparesCommonSubsetAndCopiesWithParticipants() {
        var r = report();
        assertEquals(2, r.lines().size());
        assertEquals(1, r.compared());
        assertEquals(300, r.mercadonaCents());
        assertEquals(240, r.lidlCents());
        assertEquals(240, r.optimizedCents());
        var copy = apply(r, Action.optimized);
        assertEquals(2, copy.count());
        em.flush();
        assertEquals(2, db.queryForObject("select count(*) from list_members where list_id=?", Integer.class, copy.listId()));
        assertEquals(2, db.queryForObject("""
                select count(*) from item_participants p join items i on p.item_id=i.id
                where i.list_id=? and product_id=71001 and quantity=4 and recurrence_every=2 and recurrence_unit='week'
                """, Integer.class, copy.listId()));
        assertEquals(1, apply(report(), Action.lidl).count());
        assertEquals(71000, db.queryForObject("select product_id from items where id=71000",Integer.class));
    }

    @Test void memberPreferencesArePrivateAndOverrideReviewedPairs() {
        assertThrows(ResourceNotFoundException.class, () -> service.compare(users.findById(-712L).orElseThrow(), -710L, warehouses, options));
        db.update("insert into reviewed_equivalences values(71000,-711,71003)");
        assertEquals(320, report().lidlCents());
        service.remember(user,-710L,warehouses,new Preference(71000L,71000L,71001L));
        assertEquals(240, report().lidlCents());
        service.remember(user,-710L,warehouses,new Preference(71000L,71000L,0L));
        assertEquals(0, report().compared());
        assertEquals(320, service.compare(users.findById(-711L).orElseThrow(), -710L, warehouses, options).lidlCents());
        service.remember(user,-710L,warehouses,new Preference(71000L,71000L,null));
        assertEquals(320, report().lidlCents());
    }

    @Test void changingPriceOrExpiryInvalidatesPreview() {
        var r = report();
        db.update("update products set unit_price_cents=75 where id=71001");
        assertThrows(BadRequestException.class, () -> apply(r, Action.replace));
        db.update("update products set valid_until=now() - interval '1 minute' where id=71001");
        assertEquals(0, report().compared());
    }

    @Test void replaceKeepsRecurrenceAndAllowsReverseComparison() {
        assertEquals(1, apply(report(), Action.replace).count());
        em.flush();
        em.clear();
        assertEquals("both",db.queryForObject("select default_store from shopping_lists where id=-710",String.class));
        assertEquals(4,db.queryForObject("select quantity from items where id=71000 and recurrence_every=2",Integer.class));
        assertEquals(240, report().originalCents());
        assertEquals(300, report().mercadonaCents());
    }
}
