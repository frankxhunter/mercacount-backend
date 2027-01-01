package com.mercacount.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

class CarrefourCatalogProviderTest {
    private final CarrefourCatalogProvider provider = new CarrefourCatalogProvider();
    private final ObjectMapper json = new ObjectMapper();
    private static final java.time.Instant NOW = java.time.Instant.parse("2027-01-01T10:00:00Z");
    private static final String META = """
            {"version":"v1","products":3,"stores":{"carrefour":2}}
            """;
    private static final byte[] DATA = """
            window.ORDO_DATA={"stores":[{"k":"otra"},{"k":"carrefour","img":"https://static.carrefour.es/img"}],
            "p":[[0,"Otro"],[1,"Leche 2 L",2.4,"Lácteos","/a.jpg","","leche/R-123/p",0,4,1.2,1],
            [1,"Arroz 1 kg",1.01,"Arroz","","","arroz/R-456/p",0,8,1.01,0]]};
            """.getBytes(StandardCharsets.UTF_8);

    @Test void appliesDailyChangesUsingGlobalPositions() throws Exception {
        var products = provider.parse(json.readTree(META), DATA, json.readTree("""
                {"gen":"2027-01-01T10:00:00+01:00","base":"v1","d":[[1,2.38,1.19]]}
                """), NOW);
        assertEquals(2, products.size());
        var milk = products.getFirst();
        assertEquals("R-123", milk.externalId());
        assertEquals(NOW.plusSeconds(47 * 3600), milk.validUntil());
        assertEquals(238, milk.unitPriceCents());
        assertEquals(119, milk.referencePriceCents());
        assertEquals("l", milk.referenceFormat());
        assertEquals("https://static.carrefour.es/img/a.jpg", milk.imageUrl());
        assertEquals("kg", products.getLast().referenceFormat());
        assertEquals(101, products.getLast().unitPriceCents());
    }

    @Test void rejectsIncompleteOrMismatchedData() throws Exception {
        var prices = json.readTree("""
                {"gen":"2027-01-01T10:00:00+01:00","base":"v1","d":[]}
                """);
        assertThrows(IOException.class, () -> provider.parse(json.readTree(META), DATA, prices, NOW.plusSeconds(47 * 3600)));
        assertThrows(IOException.class, () -> provider.parse(json.readTree(META.replace("v1","v2")), DATA, prices, NOW));
        assertThrows(IOException.class, () -> provider.parse(json.readTree(META.replace(":2",":3")), DATA, prices, NOW));
    }

    @Test
    @EnabledIfSystemProperty(named = "carrefour.live", matches = "true")
    void loadsReferenceCatalog() {
        var products = new ArrayList<ProductData>();
        provider.fetchCatalog("ES", products::addAll);
        assertTrue(products.stream().anyMatch(p -> p.name().toLowerCase().contains("arroz")));
        System.out.println("Carrefour: " + products.size());
    }
}
