package com.mercacount.services;

import com.mercacount.catalog.CatalogProvider;
import com.mercacount.catalog.ProductData;
import com.mercacount.exceptions.CatalogUnavailableException;
import com.mercacount.models.Warehouse;
import com.mercacount.repositories.WarehouseRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CatalogSyncServiceTest {

    @Mock
    CatalogProvider provider;
    @Mock
    WarehouseRepository warehouses;
    @Mock
    CatalogWriter writer;

    CatalogSyncService service;
    Warehouse warehouse;

    @BeforeEach
    void setUp() {
        when(provider.storeId()).thenReturn("mercadona");
        service = new CatalogSyncService(List.of(provider), warehouses, writer);
        warehouse = new Warehouse("mercadona", "bcn1");
        warehouse.setId(1L);
        when(warehouses.findById(1L)).thenReturn(Optional.of(warehouse));
    }

    private void providerReturns(int count) {
        doAnswer(inv -> {
            Consumer<List<ProductData>> consumer = inv.getArgument(1);
            List<ProductData> batch = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                batch.add(new ProductData("id" + i, "Producto " + i, null, null, 100, null, null, null));
            }
            consumer.accept(batch);
            return null;
        }).when(provider).fetchCatalog(eq("bcn1"), any());
    }

    @Test
    void healthySyncDeactivatesStaleProducts() {
        warehouse.setProductCount(100);
        providerReturns(80);

        service.sync(1L);

        verify(writer).publish(eq(1L), any(), any(Instant.class));
        assertEquals(Warehouse.STATUS_OK, warehouse.getLastSyncStatus());
        assertEquals(80, warehouse.getProductCount());
    }

    @Test
    void firstSyncIsAccepted() {
        providerReturns(3);

        service.sync(1L);

        assertEquals(Warehouse.STATUS_OK, warehouse.getLastSyncStatus());
        assertEquals(3, warehouse.getProductCount());
    }

    @Test
    void suspiciouslySmallSyncKeepsExistingProducts() {
        warehouse.setProductCount(100);
        providerReturns(10);

        service.sync(1L);

        verify(writer, never()).publish(any(), any(), any());
        assertEquals(Warehouse.STATUS_SUSPICIOUS, warehouse.getLastSyncStatus());
        assertEquals(100, warehouse.getProductCount());
    }

    @Test
    void failedSyncKeepsExistingProducts() {
        warehouse.setProductCount(100);
        doThrow(new CatalogUnavailableException("down")).when(provider).fetchCatalog(eq("bcn1"), any());

        service.sync(1L);

        verify(writer, never()).publish(any(), any(), any());
        assertEquals(Warehouse.STATUS_FAILED, warehouse.getLastSyncStatus());
        assertEquals(100, warehouse.getProductCount());
    }

    @Test void interruptedDownloadNeverPublishesEarlyBatches() {
        doAnswer(inv -> {
            Consumer<List<ProductData>> consumer = inv.getArgument(1);
            consumer.accept(List.of(new ProductData("a", "Arroz", null, null, 150, null, null, null)));
            throw new CatalogUnavailableException("incomplete");
        }).when(provider).fetchCatalog(eq("bcn1"), any());
        service.sync(1L);
        verifyNoInteractions(writer);
        assertEquals(Warehouse.STATUS_FAILED, warehouse.getLastSyncStatus());
    }
}
