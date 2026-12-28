package com.mercacount.services;

import com.mercacount.models.Warehouse;
import com.mercacount.repositories.WarehouseRepository;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "catalog.scheduling", matchIfMissing = true)
public class CatalogScheduler {

    private final CatalogSyncService sync;

    private final WarehouseRepository warehouses;

    public CatalogScheduler(CatalogSyncService sync, WarehouseRepository warehouses) {
        this.warehouses = warehouses;
        this.sync = sync;
    }

    /** Actualiza el surtido oficial al iniciar si ya se usa Lidl. */
    @EventListener(ApplicationReadyEvent.class)
    public void refreshLidl() {
        var cutoff = java.time.Instant.now().minus(java.time.Duration.ofHours(24));
        for (var w : warehouses.findAll()) {
            if (!"lidl".equals(w.getStore()) || Warehouse.STATUS_PARTIAL.equals(w.getLastSyncStatus())) continue;
            if (w.getLastSyncFinishedAt() == null || w.getLastSyncFinishedAt().isBefore(cutoff)
                    || Warehouse.STATUS_RUNNING.equals(w.getLastSyncStatus()))
                sync.requestSync(w.getId());
        }
    }

    @Scheduled(cron = "${catalog.sync-cron}")
    public void refresh() {
        sync.requestSyncAll();
    }
}
