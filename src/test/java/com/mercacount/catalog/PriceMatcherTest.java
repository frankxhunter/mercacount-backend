package com.mercacount.catalog;

import com.mercacount.dto.CatalogDtos.ProductResponse;
import org.junit.jupiter.api.Test;
import java.util.List;

import static com.mercacount.catalog.PriceMatcher.*;
import static org.junit.jupiter.api.Assertions.*;

class PriceMatcherTest {
    private Entry product(long id, String name, String pack, int price) {
        return describe(new ProductResponse(id, "id", name, pack, null, price, null, null, null,
                id == 1 ? "mercadona" : "lidl"));
    }

    @Test void packAlreadyContainsTotalVolume() {
        var milk = describe(new ProductResponse(1L,"a","Leche entera Hacendado","Pack-6 6 x 6 l",null,
                576,96,"L",null,"mercadona"));
        var result = convert(milk, 2, product(2, "Leche entera Milbona", "1l", 95));
        assertEquals(12, result.quantity());
        assertEquals(1140, result.totalCents());
        assertNull(product(1,"Leche","Pack-6 6 x 6 l",576).size());
        assertEquals(2, convert(product(1, "Huevos grandes L", "12 ud", 300),1,
                product(2, "Huevos L", "6Stk.", 140)).quantity());
    }

    @Test void onlyWholePacksAndNoIncompatibleUnits() {
        var source = product(1, "Arroz", "1 kg", 200);
        var target = product(2, "Arroz", "750g", 140);
        assertEquals(280, convert(source, 1, target).totalCents());
        assertEquals(187, convert(source, 1, target).perUnitCents());
        assertEquals(4, convert(source, 3, target).quantity());
        assertNull(convert(source, 1, product(3, "Arroz", "1 L", 50)));
        assertNull(convert(source, 1, product(3, "Arroz", "A granel", 50)));
        assertNull(convert(source, 1, product(3, "Arroz", "1 kg", 0)));
    }

    @Test void personalAndReviewedChoicesDoNotOverrideRestrictions() {
        var from = product(1, "Leche entera sin lactosa", "1 L", 100);
        for (String name : List.of("Leche entera", "Leche desnatada sin lactosa", "Leche de soja")) {
            assertNull(match(from, 1, List.of(product(2, name, "1l", 90)), Policy.standard, n -> 1, 2L, 2L).selected());
        }
    }

    @Test void cheaperPackOnlyWinsWhenChosenAndNeverBySemanticSimilarityAlone() {
        var from = product(1, "Arroz largo Hacendado", "1 kg", 150);
        var offers = List.of(product(2,"Arroz largo Campo Largo","1 kg",140),
                product(3,"Arroz largo Golden Sun","500 g",60), product(4,"Arroz basmati","1 kg",50));
        assertEquals(140, match(from,1,offers,Policy.standard,n -> 1,null,null).selected().totalCents());
        assertEquals(120, match(from,1,offers,Policy.cheapest,n -> 1,null,null).selected().totalCents());
        assertNull(match(from,1,offers,Policy.exact,n -> 1,null,null).selected());
        assertNull(match(from,1,List.of(offers.getLast()),Policy.standard,n -> 1,null,null).selected());
        assertNull(match(from,1,offers,Policy.standard,n -> 1,0L,2L).selected());
    }
}
