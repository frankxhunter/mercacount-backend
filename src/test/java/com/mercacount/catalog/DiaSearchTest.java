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
}
