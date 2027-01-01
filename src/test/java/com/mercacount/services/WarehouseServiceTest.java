package com.mercacount.services;

import com.mercacount.catalog.CatalogProvider;
import com.mercacount.exceptions.BadRequestException;
import com.mercacount.models.PostalCodeWarehouse;
import com.mercacount.models.Warehouse;
import com.mercacount.repositories.PostalCodeWarehouseRepository;
import com.mercacount.repositories.WarehouseRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WarehouseServiceTest {

    @Mock
    CatalogProvider provider;
    @Mock
    WarehouseRepository warehouses;
    @Mock
    PostalCodeWarehouseRepository postalCodes;
    @Mock
    CatalogSyncService sync;

    WarehouseService service;

    @BeforeEach
    void setUp() {
        when(provider.storeId()).thenReturn("mercadona");
        service = new WarehouseService(List.of(provider), warehouses, postalCodes, sync);
    }

    @Test
    void cachedMappingDoesNotCallTheStore() {
        Warehouse w = new Warehouse("mercadona", "bcn1");
        w.setId(1L);
        w.setLastSyncStatus(Warehouse.STATUS_OK);
        PostalCodeWarehouse mapping = new PostalCodeWarehouse();
        mapping.setWarehouse(w);
        mapping.setResolvedAt(java.time.Instant.now());
        when(postalCodes.findByStoreAndPostalCode("mercadona", "08001")).thenReturn(Optional.of(mapping));

        assertSame(w, service.forPostalCode("mercadona", "08001"));
        verify(provider, never()).resolveWarehouse(any());
        verify(sync, never()).requestSync(any());
    }

    @Test
    void newPostalCodeIsResolvedStoredAndTriggersFirstSync() {
        when(postalCodes.findByStoreAndPostalCode("mercadona", "08001")).thenReturn(Optional.empty());
        when(provider.resolveWarehouse("08001")).thenReturn(Optional.of("bcn1"));
        when(warehouses.findByStoreAndCode("mercadona", "bcn1")).thenReturn(Optional.empty());
        when(warehouses.save(any(Warehouse.class))).thenAnswer(i -> {
            Warehouse saved = i.getArgument(0);
            saved.setId(5L);
            return saved;
        });
        when(postalCodes.save(any(PostalCodeWarehouse.class))).thenAnswer(i -> i.getArgument(0));

        Warehouse result = service.forPostalCode("mercadona", "08001");

        assertEquals("bcn1", result.getCode());
        verify(sync).requestSync(5L);
    }

    @Test
    void undeliverablePostalCodeIsRejectedAndNotCached() {
        when(postalCodes.findByStoreAndPostalCode("mercadona", "07001")).thenReturn(Optional.empty());
        when(provider.resolveWarehouse("07001")).thenReturn(Optional.empty());

        assertThrows(BadRequestException.class, () -> service.forPostalCode("mercadona", "07001"));
        verify(postalCodes, never()).save(any());
    }

    @Test
    void invalidPostalCodesNeverReachTheStore() {
        assertThrows(BadRequestException.class, () -> service.forPostalCode("mercadona", "99999"));
        assertThrows(BadRequestException.class, () -> service.forPostalCode("mercadona", "abc12"));
        verify(provider, never()).resolveWarehouse(any());
    }

    @Test void refreshesAnOldPostalMapping() {
        var mapping = new PostalCodeWarehouse();
        mapping.setWarehouse(new Warehouse("mercadona", "old"));
        mapping.setResolvedAt(java.time.Instant.EPOCH);
        var current = new Warehouse("mercadona", "new");
        current.setId(42L);
        when(postalCodes.findByStoreAndPostalCode("mercadona", "08001")).thenReturn(Optional.of(mapping));
        when(provider.resolveWarehouse("08001")).thenReturn(Optional.of("new"));
        when(warehouses.findByStoreAndCode("mercadona", "new")).thenReturn(Optional.of(current));
        assertSame(current, service.forPostalCode("mercadona","08001"));
        verify(postalCodes).save(mapping);
        verify(sync).requestSync(42L);
    }
}
