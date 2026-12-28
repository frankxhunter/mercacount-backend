package com.mercacount.services;

import com.mercacount.catalog.CatalogProvider;
import com.mercacount.exceptions.CatalogUnavailableException;
import com.mercacount.models.Warehouse;
import com.mercacount.repositories.WarehouseRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class CatalogSyncService {

    private static final Logger log = LoggerFactory.getLogger(CatalogSyncService.class);

    /** Si una sincronización trae menos de esta fracción de los productos anteriores, no se desactiva nada. */
    static final double MIN_RATIO_TO_DEACTIVATE = 0.5;

    private final Map<String, CatalogProvider> providers;
    private final WarehouseRepository warehouses;
    private final CatalogWriter writer;

    private final Set<Long> running = ConcurrentHashMap.newKeySet();
    // Un solo hilo: los almacenes se descargan de uno en uno para no machacar a la tienda
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    public CatalogSyncService(List<CatalogProvider> providers, WarehouseRepository warehouses, CatalogWriter writer) {
        this.providers = providers.stream().collect(Collectors.toMap(CatalogProvider::storeId, Function.identity()));
        this.warehouses = warehouses;
        this.writer = writer;
    }

    public boolean isRunning(Long warehouseId) {
        return running.contains(warehouseId);
    }

    /** Encola la sincronización del almacén en segundo plano. Devuelve false si ya hay una en curso. */
    public boolean requestSync(Long warehouseId) {
        if (!running.add(warehouseId)) {
            return false;
        }
        try {
            executor.submit(() -> {
                try {
                    sync(warehouseId);
                } finally {
                    running.remove(warehouseId);
                }
            });
        } catch (RuntimeException e) {
            running.remove(warehouseId);
            throw e;
        }
        return true;
    }

    /** Sincronización completa y síncrona de un almacén. Nunca lanza: deja el resultado en el estado del almacén. */
    public void sync(Long warehouseId) {
        Warehouse w = warehouses.findById(warehouseId).orElse(null);
        if (w == null) {
            return;
        }
        CatalogProvider provider = providers.get(w.getStore());
        if (provider == null) {
            log.error("No catalog provider for store {}", w.getStore());
            return;
        }
        Instant started = Instant.now();
        w.setLastSyncStartedAt(started);
        w.setLastSyncStatus(Warehouse.STATUS_RUNNING);
        warehouses.save(w);

        AtomicInteger seen = new AtomicInteger();
        try {
            provider.fetchCatalog(w.getCode(), batch -> seen.addAndGet(writer.upsertBatch(warehouseId, batch, started)));
        } catch (Exception e) {
            log.error("Catalog sync failed for {}/{}", w.getStore(), w.getCode(), e);
            w.setLastSyncStatus(Warehouse.STATUS_FAILED);
            w.setLastSyncFinishedAt(Instant.now());
            warehouses.save(w);
            return;
        }

        int total = seen.get();
        int previous = w.getProductCount();
        if (total == 0 || (previous > 0 && total < previous * MIN_RATIO_TO_DEACTIVATE)) {
            // Posible cambio de la API o respuesta incompleta: conservamos lo que había
            log.warn("Suspicious sync for {}/{}: {} products (previously {}); nothing deactivated",
                    w.getStore(), w.getCode(), total, previous);
            w.setLastSyncStatus(Warehouse.STATUS_SUSPICIOUS);
        } else {
            int deactivated = writer.deactivateStale(warehouseId, started);
            log.info("Sync {}/{} done: {} products, {} deactivated", w.getStore(), w.getCode(), total, deactivated);
            w.setProductCount(total);
            w.setLastSyncStatus(Warehouse.STATUS_OK);
        }
        w.setLastSyncFinishedAt(Instant.now());
        warehouses.save(w);
    }

    /** Lanza la sincronización de todos los almacenes conocidos (la usa el refresco programado). */
    public void requestSyncAll() {
        for (Warehouse w : warehouses.findAll()) {
            // Las consultas puntuales de Lidl no suscriben la sucursal al catálogo completo.
            if (Warehouse.STATUS_PARTIAL.equals(w.getLastSyncStatus())) continue;
            requestSync(w.getId());
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
