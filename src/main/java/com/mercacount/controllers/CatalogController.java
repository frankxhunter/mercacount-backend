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
    private final com.mercacount.catalog.LidlStores lidlStores;

    /** Busca en el catálogo del almacén que corresponde al código postal del usuario. */
    @GetMapping("/search")
    public ProductPage search(Principal principal,
                              @RequestParam(required = false) String q,
                              @RequestParam(defaultValue = "mercadona") String store,
                              @RequestParam(defaultValue = "false") boolean suggestions,
                              @RequestParam(defaultValue = "0") int page,
                              @RequestParam(defaultValue = "20") int size) {
        var user = currentUser.get(principal);
        var results = catalog.search(user, q, page, size, store, suggestions);
        String label = null;
        if (!"mercadona".equalsIgnoreCase(store.trim())) {
            var branch = lidlStores.forPostalCode(user.getPostalCode());
            label = branch.name() + (branch.postalCode().equals(user.getPostalCode()) ? "" : " (referencia)");
        }
        return ProductPage.from(results, label);
    }

    @GetMapping("/products/{id}")
    public ProductResponse product(Principal principal, @PathVariable Long id) {
        return ProductResponse.from(catalog.get(currentUser.get(principal), id));
    }
}
