package com.mercacount.services;

import com.mercacount.models.StoreSelection;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.mercacount.catalog.*;
import com.mercacount.catalog.BranchDirectory.Option;
import com.mercacount.dto.CatalogDtos.SearchResult;
import com.mercacount.dto.CatalogDtos.NearbyOffer;
import com.mercacount.repositories.WarehouseRepository;
import com.mercacount.exceptions.BadRequestException;
import com.mercacount.exceptions.ResourceNotFoundException;
import com.mercacount.models.*;
import com.mercacount.repositories.PostalCodeWarehouseRepository;
import com.mercacount.repositories.ProductRepository;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

@Service
@RequiredArgsConstructor
public class NearbyCatalog {
    private final BranchDirectory directory;
    private final CatalogService catalog;
    private final WarehouseService warehouses;
    private final PostalCodeWarehouseRepository mappings;
    private final ProductRepository products;
    private final WarehouseRepository knownWarehouses;
    private final LidlCatalogProvider lidl;
    private final CatalogWriter writer;
    private final ExecutorService pool = new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(24), new ThreadPoolExecutor.AbortPolicy());
    private final Cache<String, Boolean> checked = Caffeine.newBuilder()
            .maximumSize(4096).expireAfterWrite(Duration.ofHours(12)).build();

    @PreDestroy
    void close() { pool.shutdownNow(); }

    public record Results(List<NearbyOffer> items, boolean pending, boolean partial) {}
    private record Source(String store, Option branch, Warehouse home, String term) {}
    private record Matches(List<SearchResult> items, boolean pending, boolean partial) {
        Matches(List<SearchResult> items, boolean pending) { this(items, pending, false); }
    }

    private List<Option> branches(ShoppingZone zone, String store, Warehouse home) {
        boolean isLidl = store.equals("lidl");
        String postal = !isLidl && zone.mercadonaStoreCode() != null
                ? directory.mercadonaPostal(zone.mercadonaStoreCode()) : zone.postalCode();
        var seen = new HashSet<String>();
        seen.add(isLidl ? home.getCode() : postal);
        return directory.list(store, zone.postalCode()).branches().stream()
                .filter(b -> b.distanceKm() != null && b.distanceKm() <= 10)
                .filter(b -> seen.add(isLidl ? LidlStores.warehouseCode(b.code()) : b.postalCode()))
                .limit(3).toList();
    }

    // Solo consulta almacenes ya conocidos. No inicia descargas al escribir.
    public List<NearbyOffer> favorites(ShoppingZone zone, String selection, String query, long userId) {
        String store = ShoppingListService.validateStore(selection);
        String q = TextNormalizer.normalize(query);
        var search = new ProductSearch(q);
        var origins = new HashMap<Long, Option>();
        var candidates = new ArrayList<SearchResult>();
        for (String chain : StoreSelection.localChains(store)) {
            var home = catalog.warehouseFor(zone, chain);
            var seen = new HashSet<Long>();
            seen.add(home.getId());
            for (var b : branches(zone, chain, home)) {
                var known = "lidl".equals(chain)
                        ? knownWarehouses.findByStoreAndCode(chain, LidlStores.warehouseCode(b.code()))
                        : mappings.findByStoreAndPostalCode(chain, b.postalCode()).map(PostalCodeWarehouse::getWarehouse);
                if (known.isEmpty() || !seen.add(known.get().getId())) continue;
                for (var product : products.nearby(known.get().getId(), home.getId(), "", userId, true)) {
                    origins.put(product.id(), b);
                    candidates.add(product);
                }
            }
        }
        if (q.isEmpty()) {
            candidates.sort(Comparator.comparing(SearchResult::purchases).reversed().thenComparing(SearchResult::name));
        } else {
            candidates = new ArrayList<>(search.rank(candidates, PageRequest.of(0, Math.max(1, candidates.size())),
                    name -> 0, Map.of()).getContent());
        }
        var unique = new LinkedHashMap<String, NearbyOffer>();
        for (var product : candidates) {
            if (product.related()) continue;
            var b = origins.get(product.id());
            unique.putIfAbsent(product.store() + ":" + product.externalId(),
                    new NearbyOffer(product, b.code(), b.name(), b.distanceKm()));
        }
        return unique.values().stream().limit(20).toList();
    }

    public Results search(ShoppingZone zone, String selection, String query, long userId) {
        String store = ShoppingListService.validateStore(selection);
        String q = TextNormalizer.normalize(query);
        if (q.length() > 255) throw new BadRequestException("Search query too long");
        var search = new ProductSearch(q);
        var tasks = new LinkedHashMap<Source, CompletableFuture<Matches>>();
        boolean partial = false, pending = false;
        for (String chain : StoreSelection.localChains(store)) {
            String term = search.nearbyTerm(chain);
            if (term.length() < 3 || term.length() > 100) continue;
            try {
                var home = catalog.warehouseFor(zone, chain);
                for (var branch : branches(zone, chain, home)) {
                    var source = new Source(chain, branch, home, term);
                    tasks.put(source, CompletableFuture.supplyAsync(() -> find(source, userId), pool));
                }
            } catch (RuntimeException e) {
                partial = true;
            }
        }
        // El límite es común a todas las tiendas. Una consulta lenta no bloquea el resto.
        CompletableFuture.allOf(tasks.values().toArray(CompletableFuture[]::new))
                .completeOnTimeout(null, 6, TimeUnit.SECONDS).exceptionally(e -> null).join();
        var offers = new LinkedHashMap<String, NearbyOffer>();
        for (var entry : tasks.entrySet()) {
            var task = entry.getValue();
            if (!task.isDone() || task.isCompletedExceptionally()) {
                partial = true;
                continue;
            }
            var matches = task.join();
            pending |= matches.pending();
            partial |= matches.partial();
            var b = entry.getKey().branch();
            for (var p : search.rank(matches.items(), PageRequest.of(0, 40), name -> 0, Map.of())) {
                if (!p.related()) offers.putIfAbsent(p.store() + ":" + p.externalId(),
                        new NearbyOffer(p, b.code(), b.name(), b.distanceKm()));
            }
        }
        return new Results(offers.values().stream().sorted(Comparator.comparingDouble(NearbyOffer::distanceKm)).toList(),
                pending, partial);
    }

    private Matches find(Source source, long userId) {
        Warehouse warehouse;
        if ("lidl".equals(source.store())) {
            String code = LidlStores.warehouseCode(source.branch().code());
            warehouse = warehouses.nearbyLidl(code);
            try {
                checked.get(code + ":" + source.term(), key -> {
                    Instant started = Instant.now();
                    var extra = lidl.lookupOrThrow(code, source.term());
                    if (!extra.isEmpty()) writer.upsertBatch(warehouse.getId(), extra, started);
                    return true;
                });
            } catch (IllegalStateException unavailable) {
                return new Matches(products.nearby(warehouse.getId(), source.home().getId(), source.term(), userId, false), false, true);
            }
        } else {
            try {
                warehouse = warehouses.forPostalCode("mercadona", source.branch().postalCode());
            } catch (BadRequestException noDelivery) {
                return new Matches(List.of(), false);
            }
            if (warehouse.getId().equals(source.home().getId())) return new Matches(List.of(), false);
            if (warehouse.getLastSyncFinishedAt() == null) return new Matches(List.of(), true);
            if (warehouse.getProductCount() == 0 && Warehouse.STATUS_FAILED.equals(warehouse.getLastSyncStatus()))
                throw new IllegalStateException("Catalog unavailable");
        }
        return new Matches(products.nearby(warehouse.getId(), source.home().getId(), source.term(), userId, false), false);
    }

    // El cliente solo indica el código. Se comprueban de nuevo zona, almacén y vigencia al añadir.
    String validate(ShoppingZone zone, Product product, String code) {
        var warehouse = product.getWarehouse();
        var store = warehouse.getStore();
        var home = catalog.warehouseFor(zone, store);
        if (home.getId().equals(warehouse.getId()) || !product.isActive() || product.getUnitPriceCents() <= 0)
            throw new ResourceNotFoundException("Product not found");
        return branches(zone, store, home).stream().filter(b -> b.code().equals(code))
                .filter(b -> "lidl".equals(store) ? LidlStores.warehouseCode(code).equals(warehouse.getCode())
                        : mappings.findByStoreAndPostalCode(store, b.postalCode())
                            .map(m -> m.getWarehouse().getId().equals(warehouse.getId())).orElse(false))
                .map(Option::name).findFirst().orElseThrow(() -> new ResourceNotFoundException("Product not found"));
    }
}
