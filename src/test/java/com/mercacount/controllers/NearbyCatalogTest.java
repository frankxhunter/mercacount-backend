package com.mercacount.controllers;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mercacount.catalog.BranchDirectory;
import com.mercacount.catalog.BranchDirectory.Option;
import com.mercacount.catalog.LidlCatalogProvider;
import com.mercacount.catalog.ProductData;
import com.mercacount.configuration.JwtService;
import com.mercacount.configuration.UserDetailsServiceImpl.AccountDetails;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "catalog.scheduling=false")
@AutoConfigureMockMvc
class NearbyCatalogTest {
    @Autowired MockMvc mvc;
    @Autowired com.mercacount.services.NearbyCatalog nearby;
    @Autowired JdbcTemplate db;
    @Autowired JwtService jwt;
    @Autowired UserDetailsService users;
    @Autowired ObjectMapper json;
    @MockitoBean BranchDirectory branches;
    @MockitoSpyBean LidlCatalogProvider lidl;

    @AfterEach
    void clean() {
        db.update("delete from shopping_lists where id=-991");
        db.update("delete from users where id in (-991,-992)");
        db.update("delete from warehouses where id in (-991,-992,-993) or code in ('ES9898','ES9899')");
    }

    private String bearer(String email) {
        return "Bearer " + jwt.generateAccessToken((AccountDetails) users.loadUserByUsername(email));
    }

    @Test
    void nearbyAcrossChainsValidatesOriginCachesAndKeepsZone() throws Exception {
        db.update("""
                insert into users(id, email, role, email_verified)
                values (-991,'near@example.test','USER',true),(-992,'far@example.test','USER',true)
                """);
        db.update("""
                insert into shopping_lists(id,name,created_by,created_at,default_store,postal_code,lidl_store_code)
                values (-991,'Compra',-991,now(),'both','08203','ES9897')
                """);
        db.update("insert into list_members(list_id,user_id,joined_at) values(-991,-991,now())");
        db.update("""
                insert into warehouses(id,store,code,last_sync_status,last_sync_finished_at,product_count)
                values (-991,'lidl','ES9897','OK',now(),1),(-992,'mercadona','near-home','OK',now(),1),
                       (-993,'mercadona','near-other','OK',now(),2)
                """);
        db.update("""
                insert into postal_code_warehouses(store,postal_code,warehouse_id,resolved_at)
                values ('mercadona','08203',-992,now()),('mercadona','08205',-993,now())
                """);
        db.update("""
                insert into products(warehouse_id,external_id,name,search_name,unit_price_cents,last_synced_at)
                values (-992,'same','Arroz vaporizado','arroz vaporizado',150,now()),
                       (-993,'same','Arroz vaporizado','arroz vaporizado',150,now()),
                       (-993,'extra','Arroz vaporizado extra','arroz vaporizado extra',150,now())
                """);
        when(branches.list("mercadona","08203")).thenReturn(new BranchDirectory.Directory(null,List.of(
                new Option("n123","08205","","","Centre",2.5))));
        when(branches.list("lidl","08203")).thenReturn(new BranchDirectory.Directory(null,List.of(
                new Option("ES9897","08203","","","Comerç",0.5),
                new Option("ES9898","08205","","","Can Feu",1.5),
                new Option("ES9899","08206","","","Otra",3.0),
                new Option("ES9900","08207","","","Lejos",10.1))));
        var rice = new ProductData("lidl-123_ES","Arroz vaporizado Campo Largo","1 kg",null,139,null,null,
                "https://mam.cdn.schwarz/m/test.png", Instant.now().plusSeconds(3600));
        doReturn(List.of(rice)).when(lidl).lookupOrThrow(anyString(),eq("vaporizado"));
        String auth = bearer("near@example.test");
        String url = "/api/catalog/nearby?listId=-991&store=both&q=arroz vaporizado";
        mvc.perform(get(url).header(AUTHORIZATION,bearer("far@example.test"))).andExpect(status().is4xxClientError());
        var response = mvc.perform(get(url).header(AUTHORIZATION,auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.partial").value(false)).andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].nearbyCode").value("ES9898"))
                .andExpect(jsonPath("$.items[1].product.externalId").value("extra"))
                .andReturn().getResponse().getContentAsByteArray();
        mvc.perform(get(url + " menos de 1€").header(AUTHORIZATION,auth))
                .andExpect(jsonPath("$.items.length()").value(0));
        verify(lidl,times(2)).lookupOrThrow(anyString(),eq("vaporizado"));
        String path = "/api/lists/-991/items";
        for (var offer : json.readTree(response).get("items")) {
            String body = """
                    {"productId":%d,"quantity":1,"kind":"once","participantIds":[-991],"nearbyCode":"%s"}
                    """;
            long id = offer.at("/product/id").asLong();
            mvc.perform(post(path).header(AUTHORIZATION,auth).contentType(APPLICATION_JSON)
                    .content(body.formatted(id,"ES9900"))).andExpect(status().isNotFound());
            mvc.perform(post(path).header(AUTHORIZATION,auth).contentType(APPLICATION_JSON)
                    .content(body.formatted(id,offer.get("nearbyCode").asText()))).andExpect(status().isCreated());
        }
        mvc.perform(get(path).header(AUTHORIZATION,auth)).andExpect(jsonPath("$[0].nearbyName").value("Centre"))
                .andExpect(jsonPath("$[1].nearbyName").value("Can Feu"));
        var zone = new com.mercacount.models.ShoppingZone("08203","ES9897",null);
        var favorites = nearby.favorites(zone, "both", "arroz", -991);
        assertEquals(2, favorites.size());
        assertEquals(true, favorites.stream().allMatch(f -> f.product().favorite()));
        assertEquals(0, nearby.favorites(zone, "both", "arroz", -992).size());
        assertEquals(0, nearby.favorites(zone, "both", "arroz menos de 1€", -991).size());
        assertEquals(1, nearby.favorites(zone, "lidl", "", -991).size());
        mvc.perform(get("/api/catalog/search?listId=-991&store=mercadona&q=arroz").header(AUTHORIZATION,auth))
                .andExpect(jsonPath("$.nearbyFavorites[0].product.favorite").value(true))
                .andExpect(jsonPath("$.nearbyFavorites[0].nearbyName").value("Centre"));
        verify(lidl,times(2)).lookupOrThrow(anyString(),eq("vaporizado"));
        assertEquals("ES9897",db.queryForObject("select lidl_store_code from shopping_lists where id=-991",String.class));
    }
}
