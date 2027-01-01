package com.mercacount.catalog.mercadona;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mercacount.catalog.ProductData;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * OJO: el JSON de ejemplo está escrito a partir de la forma que describe el ejemplo del proyecto, no de una
 * respuesta real. Sustituir por una respuesta real de la API cuando se capture (ver docs/CATALOGO.md).
 */
class MercadonaProductMapperTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private ProductData map(String json, String category) throws Exception {
        return MercadonaProductMapper.fromJson(mapper.readTree(json), category);
    }

    @Test
    void includesKnownVolume() throws Exception {
        var data = map("""
                {"id":"1","display_name":"Aceite","packaging":"Garrafa",
                 "price_instructions":{"unit_price":"16.25","unit_size":5.0,"size_format":"l"}}
                """, "Aceite");
        assertEquals("Garrafa 5 l", data.packaging());
    }

    @Test
    void mapsPriceToCents() throws Exception {
        ProductData d = map("""
                {"id":"4241","display_name":"Aceite de oliva 0,4º Hacendado","packaging":"Garrafa",
                 "thumbnail":"https://img/x.jpg",
                 "price_instructions":{"unit_price":"9.45","reference_price":"9.45","reference_format":"L"}}
                """, "Aceite");
        assertEquals("4241", d.externalId());
        assertEquals(945, d.unitPriceCents());
        assertEquals(945, d.referencePriceCents());
        assertEquals("L", d.referenceFormat());
        assertEquals("Aceite", d.category());
    }

    @Test
    void acceptsCommaDecimalsAndRoundsHalfUp() throws Exception {
        assertEquals(125, map("{\"id\":\"1\",\"display_name\":\"A\",\"price_instructions\":{\"unit_price\":\"1,25\"}}", null).unitPriceCents());
        assertEquals(100, map("{\"id\":\"1\",\"display_name\":\"A\",\"price_instructions\":{\"unit_price\":\"0.995\"}}", null).unitPriceCents());
    }

    @Test
    void skipsProductsWithoutUsablePrice() throws Exception {
        assertNull(map("{\"id\":\"1\",\"display_name\":\"A\",\"price_instructions\":{}}", null));
        assertNull(map("{\"id\":\"1\",\"display_name\":\"A\",\"price_instructions\":{\"unit_price\":\"abc\"}}", null));
        assertNull(map("{\"id\":\"1\",\"display_name\":\"A\",\"price_instructions\":{\"unit_price\":\"-1\"}}", null));
    }

    @Test
    void usesFirstCategoryWhenNoneGiven() throws Exception {
        ProductData d = map("""
                {"id":"1","display_name":"A","categories":[{"name":"Lácteos"}],
                 "price_instructions":{"unit_price":"1.00"}}
                """, null);
        assertEquals("Lácteos", d.category());
    }

    @Test void verifiesEstimatedPieceAgainstBulkPrice() throws Exception {
        var banana = """
                {"id":"1","display_name":"Plátano","price_instructions":{"approx_size":true,
                "size_format":"kg","unit_size":0.154,"bulk_price":"2.45","unit_price":"0.38",
                "reference_price":"2.450","reference_format":"kg"}}
                """;
        var data = map(banana, "Fruta");
        assertEquals(38, data.unitPriceCents());
        assertEquals(245, data.referencePriceCents());
        assertTrue(data.packaging().contains("aprox"));
        assertNull(map(banana.replace("0.38","2.45"), "Fruta"));
    }
}
