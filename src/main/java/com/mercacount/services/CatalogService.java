package com.mercacount.services;

import com.mercacount.models.ShoppingZone;
import com.mercacount.models.StoreSelection;
import com.mercacount.catalog.DiaSearch;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import com.mercacount.catalog.PriceMatcher;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.Instant;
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
    private final DiaSearch dia;
    private final java.util.concurrent.Semaphore diaSlots = new java.util.concurrent.Semaphore(4);
    private enum DiaStatus { OK, NO_DELIVERY, UNAVAILABLE }
    private final Cache<String, DiaStatus> diaQueries = Caffeine.newBuilder()
            .maximumSize(2000).expireAfterWrite(Duration.ofHours(2)).build();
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
        return searchPage(user, query, page, size, selection, suggestions, zone).results();
    }

    public record SearchPage(Page<SearchResult> results, String diaWarning) {}

    public SearchPage searchPage(User user, String query, int page, int size, String selection, boolean suggestions, ShoppingZone zone) {
        var stores = StoreSelection.parse(selection);
        String q = TextNormalizer.normalize(query);
        if (q.length() > 255) throw new BadRequestException("Search query too long");
        var ids = new java.util.ArrayList<Long>();
        Warehouse branch = null;
        Warehouse diaWarehouse = null;
        for (String store : stores) {
            var warehouse = warehouseFor(zone, store);
            ids.add(warehouse.getId());
            if ("lidl".equals(store)) branch = warehouse;
            if ("dia".equals(store)) diaWarehouse = warehouse;
        }
        PageRequest pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), MAX_PAGE_SIZE));
        if (q.isEmpty()) return new SearchPage(products.browse(ids, user.getId(), suggestions, pageable), null);
        var search = new ProductSearch(q);
        var diaStatus = diaWarehouse != null && page == 0 ? refreshDia(diaWarehouse, search.diaTerm()) : DiaStatus.OK;
        if (diaStatus == DiaStatus.NO_DELIVERY) {
            if (stores.size() == 1) throw new BadRequestException("Dia does not deliver to this postal code");
            ids.remove(diaWarehouse.getId());
        }
        var affinity = preferences.map(provider -> provider.affinity(user.getId(), q)).orElseGet(java.util.Map::of);
        var similarity = semantics.scorer(search.semanticQuery());
        var results = search.rank(products.candidates(ids, user.getId()), pageable, similarity, affinity);
        if (diaStatus == DiaStatus.UNAVAILABLE && results.isEmpty() && stores.size() == 1)
            throw new CatalogUnavailableException("Dia search temporarily unavailable");
        String lookup = search.lookupTerm();
        if (branch != null && page == 0 && lookup.length() >= 3 && lookup.length() <= 100
                && results.getContent().stream().noneMatch(p -> "lidl".equals(p.store()))
                && lookupSlot.tryAcquire()) {
            try {
                Instant started = Instant.now();
                var extra = lidl.lookup(branch.getCode(), lookup);
                if (!extra.isEmpty()) {
                    writer.upsertBatch(branch.getId(), extra, started);
                    results = search.rank(products.candidates(ids, user.getId()), pageable, similarity, affinity);
                }
            } finally {
                lookupSlot.release();
            }
        }
        return new SearchPage(results, diaStatus == DiaStatus.OK ? null : diaStatus.name());
    }

    // Only public catalog product names leave the server. Keep requests bounded on large lists.
    boolean prepareDia(ShoppingZone zone, List<String> names) {
        if (names.isEmpty()) return true;
        var warehouse = warehouseFor(zone, "dia");
        var terms = names.stream().map(PriceMatcher::lookupTerm).filter(t -> t.length() >= 3).distinct().toList();
        var deadline = Instant.now().plusSeconds(6);
        boolean complete = true;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < terms.size(); i += 3) {
                if (Instant.now().isAfter(deadline)) return false;
                var requests = terms.subList(i, Math.min(i + 3, terms.size())).stream()
                        .map(term -> CompletableFuture.supplyAsync(() -> refreshDia(warehouse, term), pool)).toList();
                for (var request : requests) {
                    var status = request.join();
                    if (status == DiaStatus.NO_DELIVERY) return false;
                    if (status != DiaStatus.OK) complete = false;
                }
            }
        }
        return complete;
    }

    boolean refreshDiaPrices(Warehouse warehouse, String term) {
        return refreshDia(warehouse, term) == DiaStatus.OK;
    }

    private DiaStatus refreshDia(Warehouse warehouse, String term) {
        if (term.length() < 3 || term.length() > 100) return DiaStatus.OK;
        try {
            return diaQueries.get(warehouse.getCode() + ":" + term, key -> {
                if (!diaSlots.tryAcquire()) throw new IllegalStateException("Dia busy");
                DiaSearch.Result batch;
                Instant started = Instant.now();
                try {
                    batch = dia.lookup(term, warehouse.getCode());
                } catch (DiaSearch.NoDelivery ignored) {
                    return DiaStatus.NO_DELIVERY;
                } finally {
                    diaSlots.release();
                }
                if (!batch.items().isEmpty()) writer.upsertBatch(warehouse.getId(), batch.items(), started);
                return batch.complete() ? DiaStatus.OK : DiaStatus.UNAVAILABLE;
            });
        } catch (IllegalStateException unavailable) {
            return DiaStatus.UNAVAILABLE;
        }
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
        if ("dia".equals(store) && zone.diaStoreCode() != null) postal = branches.diaPostal(zone.diaStoreCode());
        Warehouse w = "lidl".equals(store) ? warehouseService.lidlFor(zone) : warehouseService.forPostalCode(store, postal);
        if ("dia".equals(store)) return w;
        if ("carrefour".equals(store) && w.getProductCount() == 0 && w.getLastSyncFinishedAt() != null)
            throw new CatalogUnavailableException("Carrefour catalog temporarily unavailable");
        if ("lidl".equals(store) && w.getLastSyncFinishedAt() == null
                && products.countByWarehouseIdAndActiveTrue(w.getId()) > 0) return w;
        if (w.getLastSyncFinishedAt() == null || (w.getProductCount() == 0 && Warehouse.STATUS_FAILED.equals(w.getLastSyncStatus()))) {
            throw new CatalogUnavailableException("The catalog for your area is being downloaded; try again in a few minutes");
        }
        return w;
    }
}
