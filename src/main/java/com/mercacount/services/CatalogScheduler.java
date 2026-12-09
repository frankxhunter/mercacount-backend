package com.mercacount.services;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class CatalogScheduler {

    private final CatalogSyncService sync;

    public CatalogScheduler(CatalogSyncService sync) {
        this.sync = sync;
    }

    @Scheduled(cron = "${catalog.sync-cron}")
    public void refresh() {
        sync.requestSyncAll();
    }
}
