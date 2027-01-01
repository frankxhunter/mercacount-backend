package com.mercacount.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mercacount.dto.CatalogDtos.SearchResult;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProductSearchTest {
    private SearchResult product(long id, String name, String pack, int price) {
        return new SearchResult(id, ""+id, name, pack, null, price, null, null, null,
                false, id == 2 ? "lidl" : "mercadona", 0L, false, null, null, null);
    }

    private List<Long> find(String q) {
        return new ProductSearch(q).rank(List.of(
                product(1,"Leche entera","Brik 1 l",120),
                product(2,"Leche sin lactosa","Botella 500 ml",110),
                product(3,"Pechuga de pollo","1 kg",470),
                product(4,"Yogur griego","125 g",95),
                product(5,"Papel higiénico","12 ud",280),
                product(6,"Mozzarella","150 g",220)),
                PageRequest.of(0,20), n -> 0, Map.of()).stream().map(SearchResult::id).toList();
    }

    @Test void flexibleText() {
        assertEquals(List.of(1L),find("ENTERA leche"));
        assertEquals(List.of(3L),find("pechu poll"));
        assertEquals(List.of(4L),find("yogures grigo"));
        assertEquals(List.of(5L),find("papel wc"));
        assertEquals(List.of(6L),find("para hacer pizza"));
        assertTrue(ProductSearch.near("lece","leche"));
        assertTrue(ProductSearch.near("leceh","leche"));
    }

    @Test void petFoodFallbackKeepsOtherSpeciesAndAccessoriesOut() {
        var items = List.of(product(1,"Pienso gatos","",150), product(2,"Pienso perros","",180),
                product(3,"Arena para gatos","",250));
        var page = new ProductSearch("alimento felino").rank(items,PageRequest.of(0,10), n -> 0, Map.of());
        assertEquals(List.of(1L),page.stream().map(SearchResult::id).toList());
        assertTrue(page.getContent().getFirst().related());
    }

    @Test void priceBoundariesAndRanges() {
        var items = List.of(product(1,"Leche","1 l",299), product(2,"Leche","1 l",300),
                product(3,"Leche","1 l",301), product(4,"Leche","Pack-6",576),
                product(5,"Leche","",0), product(6,"3 bocadillos","",490));
        java.util.function.Function<String,List<Long>> search = q -> new ProductSearch(q)
                .rank(items,PageRequest.of(0,20), n -> 0,Map.of()).stream().map(SearchResult::id).toList();
        for (String q : List.of("Leche de mas de 3€","leche más de 3 euros","leche >3€","leche por encima de 3"))
            assertEquals(List.of(3L,4L),search.apply(q),q);
        assertEquals(List.of(2L,3L,4L),search.apply("leche desde 3€"));
        assertEquals(List.of(2L,3L),search.apply("leche entre 3 € y 3,01 euros"));
        assertEquals(List.of(1L,2L),search.apply("leche de 2.99 a 3€"));
        assertEquals(List.of(1L),search.apply("leche <3€"));
        assertEquals(List.of(2L),search.apply("leche >=3 y <=3"));
        assertEquals(List.of(2L),search.apply("leche de Lidl desde 3€"));
        assertEquals(List.of(3L),search.apply("leche 1l >3€"));
        assertTrue(search.apply("leche desde 5 hasta 3").isEmpty());
        assertEquals("leche",new ProductSearch("Leche de mas de 3€").semanticQuery());
    }

    @Test void filters() {
        assertEquals(List.of(1L),find("leche 1000 ml"));
        assertEquals(List.of(2L),find("leche 0,5l"));
        assertEquals(List.of(3L),find("pollo de un kilo"));
        assertEquals(List.of(2L),find("leche de Lidl"));
        assertEquals(List.of(2L),find("leche menos de 1,20 euros"));
        assertEquals(List.of(2L,1L),find("leche barata"));
        assertTrue(find("pollo hasta 4 €").isEmpty());
    }

    @Test void constraintsPrecedeSemanticAndLearnedScores() {
        var items = List.of(product(1,"Leche entera","",100),product(2,"Leche sin lactosa","",120));
        var page = new ProductSearch("leche sin lactosa").rank(items,PageRequest.of(0,10), n -> 1,Map.of(1L,100.0));
        assertEquals(1,page.getTotalElements());
        assertEquals(2L,page.getContent().getFirst().id());
        var related = new ProductSearch("lacteos").rank(items,PageRequest.of(0,1), n -> .8,Map.of(2L,1.0));
        assertTrue(related.getContent().getFirst().related());
        assertEquals(2L,related.getContent().getFirst().id());
    }

    @Test void localModel() {
        String url = System.getenv("TEST_EMBED_URL");
        if (url == null) return;
        var jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(),eq(String.class))).thenReturn(List.of("Pienso gatos","Detergente","Cereales"));
        var index = new SemanticIndex(jdbc,new ObjectMapper(),url);
        index.refresh();
        var score = index.scorer("comida para gato");
        assertTrue(score.applyAsDouble("Pienso gatos") > .68);
        assertTrue(score.applyAsDouble("Detergente") < .68);
        var milk = index.scorer("leche");
        assertTrue(milk.applyAsDouble("Detergente") < .68);
        assertTrue(milk.applyAsDouble("Cereales") < .68);
    }
}
