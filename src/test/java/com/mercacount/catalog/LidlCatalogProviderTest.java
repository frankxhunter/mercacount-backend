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
    void sabadellUsesNearestBranchForBothPickerAndCatalogUnlessOverridden() throws Exception {
        var canFeu = new LidlStores.Store("ES0243", "Can Feu", "08205", "Sabadell", "", 41.54223, 2.09367);
        var passeig = new LidlStores.Store("ES2014", "Passeig Comerç", "08203", "Sabadell", "", 41.52999, 2.10902);
        var stores = new LidlStores() {
            @Override public java.util.List<Store> directory() {
                return java.util.List.of(canFeu, passeig);
            }
        };
        assertThrows(IllegalStateException.class, () -> new LidlCatalogProvider(stores).lookupOrThrow("ES9999","leche"));
        var options = new BranchDirectory(stores).list("lidl", "08204");
        assertEquals("ES2014", options.automatic());
        assertEquals(0.7, options.branches().getFirst().distanceKm());
        assertEquals("ES2014", new LidlCatalogProvider(stores).resolveWarehouse("08204").orElseThrow());
        assertEquals(canFeu, stores.selected("ES0243", "08204"));
        // Can Feu comparte el 08205, pero Passeig Comerç está más cerca del centro postal.
        assertEquals(canFeu, stores.forPostalCode("08205"));
        assertEquals("ES0243", new BranchDirectory(stores).list("lidl","08205").automatic());
        assertEquals(passeig, stores.selected("ES2014", "08205"));
        assertEquals(canFeu, stores.selected("ES0243", "08205"));
        assertThrows(com.mercacount.exceptions.CatalogUnavailableException.class,
                () -> LidlStores.match(java.util.List.of(), "08204"));
    }

    @Test
    void onlyInStockWithPriceAndRealPhoto() throws Exception {
        assertNotNull(parse(WATER.replace("Available", "LowStock")));
        assertNull(parse(WATER.replace("Available", "NoStock")));
        assertNull(parse(WATER.replace("0.26", "0")));
        assertNull(parse(WATER.replace("mam.cdn.schwarz", "example.com")));
        assertNull(parse(WATER.replace("false", "true")));
    }

    @Test void regularPriceExpiresAtNextCampaignBoundary() throws Exception {
        var offer = WATER.replace("\"price\":", """
                "lidlPlusOffer":{"largePartNumeric":0.19,"startValidityDateUtc":"1970-01-01T00:00:00Z",
                "endValidityDateUtc":"1970-01-01T03:00:00Z"},"price":
                """);
        assertEquals(26, parse(offer).unitPriceCents());
        assertEquals(Instant.EPOCH.plusSeconds(10800), parse(offer).validUntil());
        assertEquals(Instant.EPOCH.plusSeconds(3600), parse(offer.replace("T00:", "T01:")).validUntil());
        assertNull(parse(offer.replace("T03:", "invalid")));
    }
}
