package com.mercacount.controllers;

import com.mercacount.dto.CatalogDtos.ProductPage;
import com.mercacount.dto.CatalogDtos.ProductResponse;
import com.mercacount.services.CatalogService;
import com.mercacount.services.CurrentUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;

@RestController
@RequestMapping("/api/catalog")
@RequiredArgsConstructor
public class CatalogController {

    private final CurrentUserService currentUser;
    private final CatalogService catalog;

    /** Busca en el catálogo del almacén que corresponde al código postal del usuario. */
    @GetMapping("/search")
    public ProductPage search(Principal principal,
                              @RequestParam(required = false) String q,
                              @RequestParam(defaultValue = "0") int page,
                              @RequestParam(defaultValue = "20") int size) {
        return ProductPage.from(catalog.search(currentUser.get(principal), q, page, size));
    }

    @GetMapping("/products/{id}")
    public ProductResponse product(Principal principal, @PathVariable Long id) {
        return ProductResponse.from(catalog.get(currentUser.get(principal), id));
    }
}
