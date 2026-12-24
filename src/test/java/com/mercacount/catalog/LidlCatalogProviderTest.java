package com.mercacount.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.*;

class LidlCatalogProviderTest {
    private static final String WATER = """
            {"id":"8807598335851_ES","title":"Agua mineral","brand":"Naturis","price":0.26,
             "symbol":"€","stockAvailability":{"stockIndicator":"Available"},"aiGeneratedImage":false,
             "subtitles":["1l = 0.17","1.5l"],"imageUrl":"https://mam.cdn.schwarz/m/6404785_m.png?im=Resize%3d(144)"}
            """;
    private ProductData parse(String json) throws Exception {
        return LidlCatalogProvider.parseProduct(new ObjectMapper().readTree(json), Instant.EPOCH);
    }

    @Test
    void separatesBottlePriceFromPricePerLitre() throws Exception {
        var water = parse(WATER);
        assertEquals("Agua mineral Naturis", water.name());
        assertEquals("1.5l", water.packaging());
        assertEquals(26, water.unitPriceCents());
        assertEquals(17, water.referencePriceCents());
        assertEquals("l", water.referenceFormat());
        assertTrue(water.imageUrl().endsWith("(384)"));
    }

    @Test
    void matchesPostalCodeAndFallsBackOnlyWhenMissing() {
        var local = new LidlStores.Store("ES0219", "Bcn-Cartagena", "08013");
        var stores = java.util.List.of(local);
        assertEquals("ES0219", LidlStores.match(stores, "08013").warehouse());
        assertEquals("ES", LidlStores.match(stores, "99999").warehouse());
        assertEquals("ES", LidlStores.match(stores, null).warehouse());
    }

    @Test
    void onlyInStockWithPriceAndRealPhoto() throws Exception {
        assertNotNull(parse(WATER.replace("Available", "LowStock")));
        assertNull(parse(WATER.replace("Available", "NoStock")));
        assertNull(parse(WATER.replace("0.26", "0")));
        assertNull(parse(WATER.replace("mam.cdn.schwarz", "example.com")));
        assertNull(parse(WATER.replace("false", "true")));
    }
}
