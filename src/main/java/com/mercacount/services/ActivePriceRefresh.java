package com.mercacount.services;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.mercacount.catalog.LidlCatalogProvider;
import com.mercacount.catalog.PriceMatcher;
import com.mercacount.models.Warehouse;
import com.mercacount.repositories.WarehouseRepository;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
@ConditionalOnProperty(name = "catalog.scheduling", matchIfMissing = true)
@RequiredArgsConstructor
@Slf4j
public class ActivePriceRefresh {
    private final JdbcTemplate db;
    private final WarehouseRepository warehouses;
    private final CatalogSyncService sync;
    private final CatalogService catalog;
    private final LidlCatalogProvider lidl;
    private final CatalogWriter writer;
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean running = new AtomicBoolean();
    private record Request(long warehouse, String term) {}
    private final Cache<Request, Boolean> attempted = Caffeine.newBuilder()
            .maximumSize(5000).expireAfterWrite(Duration.ofHours(2)).build();

    @Scheduled(fixedDelayString = "PT15M", initialDelayString = "PT1M")
    public void schedule() {
        if (!running.compareAndSet(false, true)) return;
        worker.execute(() -> {
            try {
                refresh();
            } catch (RuntimeException error) {
                log.error("Active price refresh failed", error);
            } finally {
                running.set(false);
            }
        });
    }

    void refresh() {
        var due = db.query("""
                select p.warehouse_id, p.name, min(p.valid_until) as expires
                from products p join items i on i.product_id=p.id
                where i.state='active' and p.active and p.valid_until <= now() + interval '6 hours'
                group by p.warehouse_id, p.name order by expires
                """, (rs, row) -> new Request(rs.getLong(1), rs.getString(2)));
        if (due.isEmpty()) return;
        var byId = new java.util.HashMap<Long, Warehouse>();
        warehouses.findAll().forEach(w -> byId.put(w.getId(), w));
        int searches = 0;
        for (var item : due) {
            var w = byId.get(item.warehouse());
            if (w == null || sync.isRunning(w.getId())) continue;
            boolean dia = "dia".equals(w.getStore());
            boolean partialLidl = "lidl".equals(w.getStore()) && Warehouse.STATUS_PARTIAL.equals(w.getLastSyncStatus());
            if (!dia && !partialLidl) {
                if (w.getLastSyncStartedAt() != null && w.getLastSyncStartedAt().isAfter(Instant.now().minusSeconds(7200))) continue;
                if (attempted.asMap().putIfAbsent(new Request(w.getId(), ""), true) == null)
                    sync.requestSync(w.getId());
                continue;
            }
            String term = dia ? PriceMatcher.lookupTerm(item.term()) : java.util.Arrays.stream(item.term().split(" "))
                    .filter(word -> word.length() >= 3).findFirst().orElse("");
            if (searches >= 20 || term.length() < 3 || term.length() > 100
                    || attempted.asMap().putIfAbsent(new Request(w.getId(), term), true) != null) continue;
            searches++;
            try {
                if (dia) {
                    if (!catalog.refreshDiaPrices(w, term)) log.warn("Incomplete Dia refresh for warehouse {}", w.getId());
                } else {
                    Instant started = Instant.now();
                    var batch = lidl.lookupOrThrow(w.getCode(), term);
                    if (!batch.isEmpty()) writer.upsertBatch(w.getId(), batch, started);
                }
            } catch (RuntimeException error) {
                log.warn("Price refresh failed for warehouse {}", w.getId(), error);
            }
        }
    }

    @PreDestroy
    void shutdown() {
        worker.shutdownNow();
    }
}
