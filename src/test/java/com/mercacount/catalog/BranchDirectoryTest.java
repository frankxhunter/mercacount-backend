package com.mercacount.catalog;

import com.mercacount.exceptions.BadRequestException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BranchDirectoryTest {
    @Test
    void usesNearestLocatedBranchOnlyWhenPostalCodeHasNoMatch() throws Exception {
        var directory = new BranchDirectory(null);
        for (String store : java.util.List.of("carrefour", "dia", "mercadona")) {
            var result = directory.list(store, "08205");
            var expected = result.branches().stream().filter(b -> b.postalCode().equals("08205"))
                    .findFirst().orElse(result.branches().get(0));
            assertNotNull(expected.distanceKm());
            assertEquals(expected.code(), result.automatic());
            assertNull(directory.list(store, "00000").automatic());
        }
    }

    @Test
    void resolvesBranchesOnlyForTheirChainAndKeepsPostalCodes() throws Exception {
        var directory = new BranchDirectory(null);
        var dia = directory.list("dia", "08204");
        var carrefour = directory.list("carrefour", "08242");
        assertEquals("08204", directory.diaPostal(dia.automatic()));
        assertEquals("08242", directory.carrefourPostal(carrefour.automatic()));
        assertThrows(BadRequestException.class, () -> directory.diaPostal(carrefour.automatic()));
        assertThrows(BadRequestException.class, () -> directory.carrefourPostal(dia.automatic()));
        assertEquals(dia.automatic(), dia.branches().getFirst().code());
        assertEquals("Carrer de Fontanella, 51", dia.branches().getFirst().address());
        assertEquals(0.3, dia.branches().getFirst().distanceKm(), 0.001);
        assertNotNull(carrefour.branches().getFirst().distanceKm());
    }
}
