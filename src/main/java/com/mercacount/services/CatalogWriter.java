package com.mercacount.services;

import com.mercacount.catalog.ProductData;
import com.mercacount.models.Product;
import com.mercacount.models.Warehouse;
import com.mercacount.repositories.ProductRepository;
import com.mercacount.repositories.WarehouseRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

/** Escrituras transaccionales del catálogo (bean aparte para que @Transactional funcione desde el sincronizador). */
@Service
public class CatalogWriter {

    private final ProductRepository products;
    private final WarehouseRepository warehouses;

    public CatalogWriter(ProductRepository products, WarehouseRepository warehouses) {
        this.products = products;
        this.warehouses = warehouses;
    }

    /** Inserta los productos nuevos y actualiza los existentes. Devuelve cuántos productos distintos procesó. */
    @Transactional
    public int upsertBatch(Long warehouseId, List<ProductData> batch, Instant syncTime) {
        Map<String, ProductData> byId = new LinkedHashMap<>();
        for (ProductData d : batch) {
            byId.put(d.externalId(), d); // un producto puede salir en varias subcategorías
        }
        if (byId.isEmpty()) {
            return 0;
        }
        // Serializa el alta concurrente desde el buscador y la actualización diaria.
        warehouses.lockForCatalog(warehouseId);
        Map<String, Product> existing = new HashMap<>();
        for (Product p : products.findByWarehouseIdAndExternalIdIn(warehouseId, byId.keySet())) {
            existing.put(p.getExternalId(), p);
        }
        Warehouse ref = warehouses.getReferenceById(warehouseId);
        List<Product> toSave = new ArrayList<>();
        for (ProductData d : byId.values()) {
            Product p = existing.get(d.externalId());
            if (p == null) {
                p = new Product(ref, d.externalId());
            }
            // Una descarga lenta no debe sustituir una consulta posterior de la misma referencia.
            if (p.getLastSyncedAt() != null && p.getLastSyncedAt().isAfter(syncTime)) continue;
            p.apply(d, syncTime);
            toSave.add(p);
        }
        products.saveAll(toSave);
        return toSave.size();
    }

    /** Publica solo descargas completas, sin mantener una transacción durante las peticiones HTTP. */
    @Transactional
    public int publish(Long warehouseId, List<ProductData> products, Instant started) {
        for (int i = 0; i < products.size(); i += 250)
            upsertBatch(warehouseId, products.subList(i, Math.min(i + 250, products.size())), started);
        return deactivateStale(warehouseId, started);
    }

    /** Desactiva los productos que el almacén ya no devuelve (no se borran: pedidos antiguos pueden referenciarlos). */
    @Transactional
    public int deactivateStale(Long warehouseId, Instant syncTime) {
        return products.deactivateNotSeenSince(warehouseId, syncTime);
    }
}
