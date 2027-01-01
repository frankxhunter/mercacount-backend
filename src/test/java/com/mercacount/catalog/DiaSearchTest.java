package com.mercacount.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class DiaSearchTest {
    private static final String MILK = """
            {"sku_id":"123","display_name":"Leche Dia pack 6 x 1 L","units_in_stock":20,
             "image":"/product_images/123/123.jpg","l2_category_description":"Leche",
             "prices":{"currency":"EUR","price":6.30,"measure_unit":"LITRO","price_per_unit":1.05,
                       "strikethrough_price":6.90,"is_club_price":false}}
            """;
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void separatesPackAndUnitPrice() throws Exception {
        var result = DiaSearch.parse(json.readTree("{\"search_items\":[" + MILK + "]}"), Instant.EPOCH, "ES");
        var milk = result.getFirst();
        assertEquals("dia-123", milk.externalId());
        assertEquals(630, milk.unitPriceCents());
        assertEquals(105, milk.referencePriceCents());
        assertEquals("l", milk.referenceFormat());
        assertEquals("https://www.dia.es/product_images/123/123.jpg", milk.imageUrl());
        assertEquals(Instant.EPOCH.plusSeconds(86400), milk.validUntil());
    }

    @Test
    void conditionalPricesUseOnlyAnAvailableOrdinaryPrice() throws Exception {
        var item = MILK.replace("\"prices\"", "\"stamp_description\":\"2x1\",\"prices\"");
        var root = json.readTree("{\"search_items\":[" + item + "]}");
        assertEquals(690, DiaSearch.parse(root, Instant.EPOCH, "ES").getFirst().unitPriceCents());
        var missing = json.readTree("{\"search_items\":[" + item.replace("6.90", "null") + "]}");
        assertTrue(DiaSearch.parse(missing, Instant.EPOCH, "ES").isEmpty());
    }

    @Test
    void excludesClubDiscountAndDiscountedReference() throws Exception {
        var root = json.readTree("{\"search_items\":[" + MILK.replace("false", "true") + "]}");
        var product = DiaSearch.parse(root, Instant.EPOCH, "ES").getFirst();
        assertEquals(690, product.unitPriceCents());
        assertNull(product.referencePriceCents());
        assertNull(product.referenceFormat());
    }

    @Test
    void skipsUnavailableAndInvalidProductsAndDetectsBrokenResponses() throws Exception {
        var root = json.readTree("{\"search_items\":[" + MILK.replace(":20", ":0") + ","
                + MILK.replace("EUR", "USD") + "," + MILK.replace("6.30", "0") + ",{}]}");
        assertTrue(DiaSearch.parse(root, Instant.EPOCH, "ES").isEmpty());
        assertThrows(IllegalStateException.class, () -> DiaSearch.parse(json.createObjectNode(), Instant.EPOCH, "ES"));
    }

    @Test
    void rejectsDefaultCatalogWhenDiaCannotServePostalCode() throws Exception {
        var root = json.readTree("""
                {"cart":{"postal_code":"28041"},"search_items":[]}
                """);
        assertThrows(DiaSearch.NoDelivery.class, () -> DiaSearch.parse(root, Instant.EPOCH, "35001"));
        assertTrue(DiaSearch.parse(root, Instant.EPOCH, "28041").isEmpty());
    }

    @Test void followsPagesAndKeepsPackCodesDistinct() throws Exception {
        var root = json.readTree("{\"pagination\":{\"page_number\":1,\"total_pages\":2},\"search_items\":[" + MILK + "]}");
        var second = json.readTree(root.toString().replace("123","123P6").replace("number\":1","number\":2"));
        var client = new DiaSearch() {
            @Override com.fasterxml.jackson.databind.JsonNode fetchPage(String query, String postal, int page, long timeout) {
                return page == 1 ? root : second;
            }
        };
        var result = client.lookup("leche","ES");
        assertTrue(result.complete());
        assertEquals("dia-123P6", result.items().getLast().externalId());
        ((com.fasterxml.jackson.databind.node.ObjectNode) second.path("pagination")).put("page_number",1);
        assertFalse(client.lookup("leche","ES").complete());
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "dia.live", matches = "true")
    void loadsMultiplePages() {
        var result = new DiaSearch().lookup("leche", "08204");
        assertTrue(result.items().size() > 100);
        assertTrue(result.items().stream().anyMatch(p -> p.externalId().endsWith("P6")));
        System.out.println("Dia: " + result.items().size() + ", complete=" + result.complete());
    }
}
