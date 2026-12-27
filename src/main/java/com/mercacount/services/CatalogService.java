package com.mercacount.services;

import com.mercacount.models.ShoppingZone;
import com.mercacount.catalog.BranchDirectory;
import com.mercacount.catalog.TextNormalizer;
import com.mercacount.catalog.SearchPreferences;
import com.mercacount.catalog.SemanticIndex;
import com.mercacount.catalog.ProductSearch;
import com.mercacount.catalog.LidlCatalogProvider;
import com.mercacount.catalog.mercadona.MercadonaCatalogProvider;
import com.mercacount.exceptions.BadRequestException;
import com.mercacount.exceptions.CatalogUnavailableException;
import com.mercacount.exceptions.ResourceNotFoundException;
import com.mercacount.dto.CatalogDtos.SearchResult;
import com.mercacount.models.Product;
import com.mercacount.models.User;
import com.mercacount.models.Warehouse;
import com.mercacount.repositories.ProductRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

@Service
@lombok.RequiredArgsConstructor
public class CatalogService {

    static final int MAX_PAGE_SIZE = 50;
    static final String DEFAULT_STORE = MercadonaCatalogProvider.STORE_ID;

    private final BranchDirectory branches;
    private final WarehouseService warehouseService;
    private final ProductRepository products;
    private final SemanticIndex semantics;
    private final java.util.Optional<SearchPreferences> preferences;

    private final LidlCatalogProvider lidl;
    private final CatalogWriter writer;
    private final java.util.concurrent.Semaphore lookupSlot = new java.util.concurrent.Semaphore(1);

    public Page<SearchResult> search(User user, String query, int page, int size) {
        return search(user, query, page, size, DEFAULT_STORE);
    }

    public Page<SearchResult> search(User user, String query, int page, int size, String selection) {
        return search(user, query, page, size, selection, false);
    }

    public Page<SearchResult> search(User user, String query, int page, int size, String selection, boolean suggestions) {
        return search(user, query, page, size, selection, suggestions, ShoppingZone.profile(user));
    }

    public Page<SearchResult> search(User user, String query, int page, int size, String selection, boolean suggestions, ShoppingZone zone) {
        String store = ShoppingListService.validateStore(selection);
        var ids = new java.util.ArrayList<Long>();
        Warehouse branch = "mercadona".equals(store) ? null : warehouseFor(zone, "lidl");
        if (branch != null) ids.add(branch.getId());
        if (!"lidl".equals(store)) ids.add(warehouseFor(zone, DEFAULT_STORE).getId());
        String q = TextNormalizer.normalize(query);
        PageRequest pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), MAX_PAGE_SIZE));
        if (q.isEmpty()) return products.browse(ids, user.getId(), suggestions, pageable);
        if (q.length() > 255) throw new BadRequestException("Search query too long");
        var search = new ProductSearch(q);
        var affinity = preferences.map(provider -> provider.affinity(user.getId(), q)).orElseGet(java.util.Map::of);
        var similarity = semantics.scorer(search.semanticQuery());
        var results = search.rank(products.candidates(ids, user.getId()), pageable, similarity, affinity);
        String lookup = search.lookupTerm();
        if (branch != null && page == 0 && lookup.length() >= 3 && lookup.length() <= 100
                && results.getContent().stream().noneMatch(p -> "lidl".equals(p.store()))
                && lookupSlot.tryAcquire()) {
            try {
                var extra = lidl.lookup(branch.getCode(), lookup);
                if (!extra.isEmpty()) {
                    writer.upsertBatch(branch.getId(), extra, java.time.Instant.now());
                    return search.rank(products.candidates(ids, user.getId()), pageable, similarity, affinity);
                }
            } finally {
                lookupSlot.release();
            }
        }
        return results;
    }

    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public Product get(ShoppingZone zone, Long productId) {
        Product product = products.findById(productId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
        Warehouse warehouse = product.getWarehouse();
        if (!warehouse.getId().equals(warehouseFor(zone, warehouse.getStore()).getId()))
            throw new ResourceNotFoundException("Product not found");
        return product;
    }

    Warehouse warehouseFor(ShoppingZone zone, String store) {
        String postal = DEFAULT_STORE.equals(store) && zone.mercadonaStoreCode() != null
                ? branches.mercadonaPostal(zone.mercadonaStoreCode()) : zone.postalCode();
        if (DEFAULT_STORE.equals(store) && postal == null) {
            throw new BadRequestException("Set your postal code first");
        }
        Warehouse w = "lidl".equals(store) ? warehouseService.lidlFor(zone) : warehouseService.forPostalCode(store, postal);
        if ("lidl".equals(store) && w.getLastSyncFinishedAt() == null
                && products.countByWarehouseIdAndActiveTrue(w.getId()) > 0) return w;
        if (w.getLastSyncFinishedAt() == null || (w.getProductCount() == 0 && Warehouse.STATUS_FAILED.equals(w.getLastSyncStatus()))) {
            throw new CatalogUnavailableException("The catalog for your area is being downloaded; try again in a few minutes");
        }
        return w;
    }
}
