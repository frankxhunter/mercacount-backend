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
    private final org.springframework.jdbc.core.JdbcTemplate db;

    @Scheduled(cron = "0 0 9 * * MON", zone = "Europe/Madrid")
    public void priceHealth() {
        var log = org.slf4j.LoggerFactory.getLogger(CatalogScheduler.class);
        db.query("""
                select w.store, count(*) as active,
                       count(*) filter (where p.unit_price_cents>0 and p.valid_until>now()) as fresh,
                       round(avg(extract(epoch from now()-p.last_synced_at)/3600)) as age_hours,
                       coalesce(max(s.samples),0) as samples, coalesce(max(s.differences),0) as differences,
                       coalesce(max(s.absolute_cents),0) as absolute_cents
                from products p join warehouses w on w.id=p.warehouse_id
                left join receipt_price_stats s on s.store=w.store
                    and s.week_start=date_trunc('week', current_date)-interval '7 days'
                where p.active group by w.store
                """, row -> {
            long active = row.getLong("active"), fresh = row.getLong("fresh");
            long samples = row.getLong("samples"), differences = row.getLong("differences");
            log.info("Price quality {} fresh={}/{} avgAgeHours={} receiptDifferences={}/{} absoluteCents={}",
                    row.getString("store"), fresh, active, row.getLong("age_hours"), differences, samples,
                    row.getLong("absolute_cents"));
            if (fresh * 10 < active * 9 || samples >= 20 && differences * 10 > samples)
                log.warn("Review price source {}", row.getString("store"));
        });
    }

    private final WarehouseRepository warehouses;

    public CatalogScheduler(CatalogSyncService sync, WarehouseRepository warehouses, org.springframework.jdbc.core.JdbcTemplate db) {
        this.db = db;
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
