package com.mercacount.services;

import com.mercacount.models.ShoppingZone;

import com.mercacount.catalog.LidlStores;
import com.mercacount.catalog.CatalogProvider;
import com.mercacount.exceptions.BadRequestException;
import com.mercacount.models.PostalCodeWarehouse;
import com.mercacount.models.Warehouse;
import com.mercacount.repositories.PostalCodeWarehouseRepository;
import com.mercacount.repositories.WarehouseRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Traduce código postal -> almacén (revalidando el reparto cada día) y lanza de forma perezosa
 * la primera descarga del catálogo del almacén. A propósito NO es @Transactional: cada escritura se confirma
 * antes de encolar la sincronización, para que el hilo de fondo ya vea el almacén.
 */
@Service
public class WarehouseService {

    private final Map<String, CatalogProvider> providers;
    private final WarehouseRepository warehouses;
    private final PostalCodeWarehouseRepository postalCodes;
    private final CatalogSyncService sync;

    public WarehouseService(List<CatalogProvider> providers, WarehouseRepository warehouses,
                            PostalCodeWarehouseRepository postalCodes, CatalogSyncService sync) {
        this.providers = providers.stream().collect(Collectors.toMap(CatalogProvider::storeId, Function.identity()));
        this.warehouses = warehouses;
        this.postalCodes = postalCodes;
        this.sync = sync;
    }

    public Warehouse forPostalCode(String store, String postalCode) {
        if ("dia".equals(store)) {
            if (postalCode != null) validate(postalCode);
            return findOrCreate(store, postalCode == null ? "ES" : postalCode, Warehouse.STATUS_PARTIAL);
        }
        if ("carrefour".equals(store)) {
            var warehouse = findOrCreate(store, "ES");
            if (warehouse.getLastSyncFinishedAt() == null || (warehouse.getProductCount() == 0
                    && warehouse.getLastSyncFinishedAt().isBefore(Instant.now().minusSeconds(300))))
                sync.requestSync(warehouse.getId());
            return warehouse;
        }
        if ("lidl".equals(store)) {
            String code = providers.get(store).resolveWarehouse(postalCode).orElseThrow();
            return lidlWarehouse(code);
        }
        validate(postalCode);
        CatalogProvider provider = providers.get(store);
        if (provider == null) {
            throw new BadRequestException("Unknown store: " + store);
        }
        var mapping = postalCodes.findByStoreAndPostalCode(store, postalCode).orElseGet(PostalCodeWarehouse::new);
        boolean fresh = mapping.getResolvedAt() != null && mapping.getResolvedAt().isAfter(Instant.now().minusSeconds(86400));
        Warehouse warehouse = fresh ? mapping.getWarehouse() : resolveAndStore(provider, store, postalCode, mapping);

        // Primera vez que alguien usa este almacén: descarga perezosa del catálogo
        if (warehouse.getLastSyncStatus() == null
                || (Warehouse.STATUS_RUNNING.equals(warehouse.getLastSyncStatus()) && !sync.isRunning(warehouse.getId()))
                || (Warehouse.STATUS_FAILED.equals(warehouse.getLastSyncStatus()) && warehouse.getProductCount() == 0
                    && warehouse.getLastSyncFinishedAt() != null
                    && warehouse.getLastSyncFinishedAt().isBefore(Instant.now().minusSeconds(60)))) {
            sync.requestSync(warehouse.getId());
        }
        return warehouse;
    }

    Warehouse lidlFor(ShoppingZone zone) {
        String code = zone.lidlStoreCode();
        if (code == null) return forPostalCode("lidl", zone.postalCode());
        return lidlWarehouse(LidlStores.warehouseCode(code));
    }

    private Warehouse lidlWarehouse(String code) {
        Warehouse warehouse = findOrCreate("lidl", code);
        if (warehouse.getLastSyncStatus() == null || Warehouse.STATUS_PARTIAL.equals(warehouse.getLastSyncStatus())
                || (Warehouse.STATUS_RUNNING.equals(warehouse.getLastSyncStatus()) && !sync.isRunning(warehouse.getId()))
                || (Warehouse.STATUS_FAILED.equals(warehouse.getLastSyncStatus())
                && warehouse.getLastSyncFinishedAt().isBefore(Instant.now().minusSeconds(60)))) {
            sync.requestSync(warehouse.getId());
        }
        return warehouse;
    }

    private Warehouse resolveAndStore(CatalogProvider provider, String store, String postalCode, PostalCodeWarehouse mapping) {
        String code = provider.resolveWarehouse(postalCode)
                .orElseThrow(() -> new BadRequestException("This store does not deliver to that postal code"));
        Warehouse warehouse = findOrCreate(store, code);
        mapping.setStore(store);
        mapping.setPostalCode(postalCode);
        mapping.setWarehouse(warehouse);
        mapping.setResolvedAt(Instant.now());
        try {
            postalCodes.save(mapping);
        } catch (DataIntegrityViolationException e) {
            // otro usuario resolvió el mismo código postal a la vez: ya está guardado
        }
        return warehouse;
    }

    Warehouse nearbyLidl(String code) {
        return findOrCreate("lidl", code, Warehouse.STATUS_PARTIAL);
    }

    private Warehouse findOrCreate(String store, String code) {
        return findOrCreate(store, code, null);
    }

    private Warehouse findOrCreate(String store, String code, String status) {
        return warehouses.findByStoreAndCode(store, code).orElseGet(() -> {
            try {
                var warehouse = new Warehouse(store, code);
                warehouse.setLastSyncStatus(status);
                return warehouses.save(warehouse);
            } catch (DataIntegrityViolationException e) {
                return warehouses.findByStoreAndCode(store, code).orElseThrow(() -> e);
            }
        });
    }

    private void validate(String postalCode) {
        if (postalCode == null || !postalCode.matches("\\d{5}")) {
            throw new BadRequestException("Postal code must have 5 digits");
        }
        int province = Integer.parseInt(postalCode.substring(0, 2));
        if (province < 1 || province > 52) {
            throw new BadRequestException("Invalid postal code");
        }
    }
}
