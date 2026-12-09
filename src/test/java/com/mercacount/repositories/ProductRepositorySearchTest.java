package com.mercacount.repositories;

import com.mercacount.catalog.ProductData;
import com.mercacount.models.Product;
import com.mercacount.models.Warehouse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ProductRepositorySearchTest {

    @Autowired
    ProductRepository products;

    @Autowired
    TestEntityManager em;

    @Test
    void searchRanksByMatchPercentAcrossPages() {
        Warehouse warehouse = new Warehouse("test", UUID.randomUUID().toString().substring(0, 20));
        em.persist(warehouse);

        save(warehouse, "Leche");
        save(warehouse, "Leche desnatada");
        save(warehouse, "Pan de leche");
        save(warehouse, "Bebida de leche");
        save(warehouse, "Pan");
        em.flush();
        em.clear();

        Page<Product> first = products.searchRanked(warehouse.getId(), "leche", PageRequest.of(0, 2));
        Page<Product> second = products.searchRanked(warehouse.getId(), "leche", PageRequest.of(1, 2));

        assertEquals(4, first.getTotalElements());
        assertEquals(List.of("leche", "leche desnatada"),
                first.getContent().stream().map(Product::getSearchName).toList());
        assertEquals(List.of("pan de leche", "bebida de leche"),
                second.getContent().stream().map(Product::getSearchName).toList());
    }

    private void save(Warehouse warehouse, String name) {
        Product product = new Product(warehouse, UUID.randomUUID().toString().substring(0, 20));
        product.apply(new ProductData(product.getExternalId(), name, null, null, 100, null, null, null), Instant.now());
        em.persist(product);
    }
}
