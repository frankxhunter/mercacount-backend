package com.mercacount.controllers;

import com.mercacount.models.StoreSelection;

import com.mercacount.services.ShoppingListService;
import com.mercacount.models.ShoppingZone;
import com.mercacount.catalog.BranchDirectory;
import com.mercacount.catalog.LidlStores;
import com.mercacount.catalog.LidlStores.Store;
import com.mercacount.dto.CatalogDtos.ProductPage;
import com.mercacount.dto.CatalogDtos.ProductResponse;
import com.mercacount.services.CatalogService;
import com.mercacount.services.ComparisonService;
import com.mercacount.exceptions.BadRequestException;
import com.mercacount.services.NearbyCatalog;
import com.mercacount.services.CurrentUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;

@RestController
@RequestMapping("/api/catalog")
@RequiredArgsConstructor
public class CatalogController {

    private final BranchDirectory branches;
    private final ShoppingListService lists;
    private final CurrentUserService currentUser;
    private final CatalogService catalog;
    private final ComparisonService comparisons;
    private final NearbyCatalog nearby;
    private final LidlStores lidlStores;

    @GetMapping("/nearby")
    public NearbyCatalog.Results nearby(Principal principal, @RequestParam Long listId,
                                        @RequestParam String q, @RequestParam String store) {
        var user = currentUser.get(principal);
        var list = lists.requireMembership(listId, user);
        if (!StoreSelection.parse(store).stream().allMatch(list::accepts))
            throw new com.mercacount.exceptions.BadRequestException("Store not allowed in this list");
        return nearby.search(ShoppingZone.resolve(user, list), store, q, user.getId());
    }

    @GetMapping("/branches")
    public BranchDirectory.Directory branches(Principal principal, @RequestParam String store,
            @RequestParam(required = false) @jakarta.validation.constraints.Pattern(regexp = "[0-9]{5}") String postalCode) {
        return branches.list(store, postalCode == null ? currentUser.get(principal).getPostalCode() : postalCode);
    }

    @GetMapping("/lidl-stores")
    public java.util.List<Store> stores() {
        return lidlStores.directory();
    }


    @GetMapping("/search")
    public ProductPage search(Principal principal,
                              @RequestParam(required = false) Long listId,
                              @RequestParam(required = false) Long comparisonItemId,
                              @RequestParam(required = false) String q,
                              @RequestParam(defaultValue = "mercadona") String store,
                              @RequestParam(defaultValue = "false") boolean suggestions,
                              @RequestParam(defaultValue = "0") int page,
                              @RequestParam(defaultValue = "20") int size) {
        var user = currentUser.get(principal);
        var zone = ShoppingZone.resolve(user, listId == null ? null : lists.requireMembership(listId, user));
        if (comparisonItemId != null && listId == null) throw new BadRequestException("Missing list");
        var results = catalog.searchPage(user, q, page, size, store, suggestions, zone);
        String label = null;
        if (StoreSelection.parse(store).contains("lidl")) {
            var branch = lidlStores.selected(zone.lidlStoreCode(), zone.postalCode());
            label = branch.label(zone.postalCode(), zone.lidlStoreCode());
        }
        var favorites = comparisonItemId == null && listId != null && page == 0
                ? nearby.favorites(zone, store, q, user.getId())
                : java.util.List.<com.mercacount.dto.CatalogDtos.NearbyOffer>of();
        var prices = comparisonItemId == null ? null
                : comparisons.searchPrices(user, listId, comparisonItemId, results.results().getContent());
        return ProductPage.from(results.results(), label, favorites, results.diaWarning(), prices);
    }

    @GetMapping("/products/{id}")
    public ProductResponse product(Principal principal, @PathVariable Long id, @RequestParam(required = false) Long listId) {
        var user = currentUser.get(principal);
        var zone = ShoppingZone.resolve(user, listId == null ? null : lists.requireMembership(listId, user));
        return ProductResponse.from(catalog.get(zone, id));
    }
}
