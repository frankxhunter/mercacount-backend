package com.mercacount.controllers;

import com.mercacount.exceptions.BadRequestException;
import com.mercacount.models.Product;
import com.mercacount.repositories.ProductRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProductImageControllerTest {
    private final ProductRepository products = mock(ProductRepository.class);
    private final ProductImageController images = new ProductImageController(products);

    @AfterEach void close() { images.close(); }

    private Product photo(long id, String url) {
        var product = new Product();
        product.setId(id);
        product.setImageUrl(url);
        return product;
    }

    @Test void rejectsExcessIdsAndForeignUrls() {
        assertThrows(BadRequestException.class, () -> images.images(Collections.nCopies(21, 1L)));
        assertThrows(BadRequestException.class, () -> images.images(List.of(-1L)));
        verifyNoInteractions(products);
        when(products.findAllById(Set.of(1L, 2L, 3L))).thenReturn(List.of(
                photo(1, "https://www.dia.es@localhost/product_images/1/a.jpg"),
                photo(2, "https://static.carrefour.es/hd_350x_/img_pim_food/../other.jpg"),
                photo(3, null)));
        assertTrue(images.images(List.of(1L, 2L, 3L)).isEmpty());
    }

    @Test
    @EnabledIfSystemProperty(named = "images.live", matches = "true")
    void loadsBothThumbnails() {
        when(products.findAllById(Set.of(1L, 2L))).thenReturn(List.of(
                photo(1, "https://www.dia.es/product_images/5873/5873_ISO_0_ES.jpg"),
                photo(2, "https://static.carrefour.es/hd_350x_/img_pim_food/197726_00_1.jpg")));
        var batch = images.images(List.of(1L, 2L));
        assertEquals(Set.of(1L, 2L), batch.keySet());
        batch.values().forEach(data -> assertTrue(data.startsWith("data:image/jpeg;base64,/9j/")));
        assertEquals(batch, images.images(List.of(1L, 2L)));
    }
}
