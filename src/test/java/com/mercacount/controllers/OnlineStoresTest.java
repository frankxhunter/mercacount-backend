package com.mercacount.controllers;
import com.mercacount.catalog.DiaSearch;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mercacount.catalog.ProductData;
import com.mercacount.configuration.JwtService;
import com.mercacount.configuration.UserDetailsServiceImpl.AccountDetails;
import org.springframework.transaction.annotation.Transactional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "catalog.scheduling=false")
@AutoConfigureMockMvc
@Transactional
class OnlineStoresTest {
    @Autowired MockMvc mvc;

    @Autowired JdbcTemplate db;
    @Autowired JwtService jwt;
    @Autowired UserDetailsService users;
    @Autowired ObjectMapper json;
    @MockitoBean com.mercacount.catalog.DiaSearch dia;

    private String bearer(String email) {
        return "Bearer " + jwt.generateAccessToken((AccountDetails) users.loadUserByUsername(email));
    }

    @Test
    void selectedDiaPostalCodeControlsSearchWithoutChangingTheCarrefourCatalog() throws Exception {
        db.update("insert into users(id,email,role,email_verified) values(-982,'area@example.test','USER',true)");
        db.update("""
                insert into shopping_lists(id,name,created_by,created_at,default_store,postal_code)
                values(-982,'Viaje',-982,now(),'carrefour,dia','08203')
                """);
        db.update("insert into list_members(list_id,user_id,joined_at) values(-982,-982,now())");
        db.update("""
                insert into warehouses(id,store,code,last_sync_status,last_sync_finished_at,product_count)
                values(-982,'carrefour','ES','OK',now(),1)
                """);
        var auth = bearer("area@example.test");
        for (String store : List.of("carrefour","dia"))
            mvc.perform(get("/api/catalog/branches?postalCode=08204&store=" + store).header(AUTHORIZATION,auth))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.branches[0].code").isNotEmpty());
        String url = "/api/catalog/search?listId=-982&store=carrefour,dia&q=leche";
        when(dia.lookup("leche","08203")).thenReturn(new DiaSearch.Result(List.of(new ProductData("111","Leche Dia 1 L",null,null,120,null,null,null)), true));
        when(dia.lookup("leche","08204")).thenReturn(new DiaSearch.Result(List.of(new ProductData("111","Leche Dia 1 L",null,null,115,null,null,null)), true));
        mvc.perform(get(url).header(AUTHORIZATION,auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].unitPriceCents").value(120));
        mvc.perform(patch("/api/lists/-982").header(AUTHORIZATION,auth).contentType(APPLICATION_JSON).content("""
                {"zone":{"postalCode":"08203","diaStoreCode":"n3149672982","carrefourStoreCode":"n10000151174"}}
                """)).andExpect(status().isOk()).andExpect(jsonPath("$.zone.diaStoreCode").value("n3149672982"))
                .andExpect(jsonPath("$.zone.carrefourStoreCode").value("n10000151174"));
        mvc.perform(get(url).header(AUTHORIZATION,auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.items[0].unitPriceCents").value(115));
        verify(dia).lookup("leche","08204");
        when(dia.lookup("avena","08204")).thenThrow(new com.mercacount.catalog.DiaSearch.NoDelivery());
        mvc.perform(get(url.replace("leche","avena")).header(AUTHORIZATION,auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.diaWarning").value("NO_DELIVERY"));
        mvc.perform(get(url.replace("leche","avena").replace("carrefour,dia","dia")).header(AUTHORIZATION,auth))
                .andExpect(status().isBadRequest());
    }

    @Test
    void mixedSearchAddRestrictAndCheckout() throws Exception {
        db.update("insert into users(id,email,role,email_verified) values(-981,'online@example.test','USER',true)");
        db.update("""
                insert into shopping_lists(id,name,created_by,created_at,default_store,postal_code)
                values(-981,'Compra',-981,now(),'carrefour,dia','08203')
                """);
        db.update("insert into list_members(list_id,user_id,joined_at) values(-981,-981,now())");
        db.update("""
                insert into warehouses(id,store,code,last_sync_status,last_sync_finished_at,product_count)
                values(-981,'carrefour','ES','OK',now(),1)
                """);
        db.update("""
                insert into products(warehouse_id,external_id,name,search_name,unit_price_cents,last_synced_at)
                values(-981,'123','Arroz Carrefour','arroz carrefour',125,now())
                """);
        when(dia.lookup("arroz", "08203")).thenReturn(new DiaSearch.Result(List.of(new ProductData("123","Arroz Dia",null,null,120,null,null,null)), true));
        var auth = bearer("online@example.test");
        String url = "/api/catalog/search?listId=-981&store=carrefour,dia&q=arroz";
        var response = mvc.perform(get(url).header(AUTHORIZATION,auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.lidlStore").isEmpty()).andReturn().getResponse();
        mvc.perform(get(url).header(AUTHORIZATION,auth)).andExpect(status().isOk());
        verify(dia).lookup("arroz", "08203");
        String path = "/api/lists/-981";
        var lines = json.createArrayNode();
        for (var product : json.readTree(response.getContentAsByteArray()).get("items")) {
            String body = """
                    {"productId":%d,"quantity":1,"kind":"once","participantIds":[-981]}
                    """.formatted(product.get("id").asLong());
            var item = mvc.perform(post(path + "/items").header(AUTHORIZATION,auth).contentType(APPLICATION_JSON).content(body))
                    .andExpect(status().isCreated()).andReturn().getResponse();
            lines.addObject().put("itemId",json.readTree(item.getContentAsByteArray()).get("id").asLong())
                    .put("quantity",1).put("unitPriceCents",130);
        }
        mvc.perform(patch(path).header(AUTHORIZATION,auth).contentType(APPLICATION_JSON)
                .content("""
                        {"defaultStore":"both"}
                        """)).andExpect(status().isBadRequest());
        var order = json.createObjectNode().put("paidBy",-981).put("shippingCents",0);
        order.set("lines", lines);
        mvc.perform(post(path + "/orders").header(AUTHORIZATION,auth).contentType(APPLICATION_JSON).content(order.toString()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.totalCents").value(260))
                .andExpect(jsonPath("$.lines[*].store", org.hamcrest.Matchers.containsInAnyOrder("carrefour","dia")));
    }
}
