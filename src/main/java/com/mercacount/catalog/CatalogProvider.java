package com.mercacount.catalog;

import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/** Adaptador de una tienda. El núcleo (listas, reparto...) solo depende de esta interfaz. */
public interface CatalogProvider {

    /** Identificador de la tienda, p. ej. "mercadona". */
    String storeId();

    /** Almacén que sirve ese código postal; vacío si la tienda no reparte allí. */
    Optional<String> resolveWarehouse(String postalCode);

    /** Descarga el catálogo del almacén entregando los productos por lotes (no lo guarda en memoria entero). */
    void fetchCatalog(String warehouseCode, Consumer<List<ProductData>> batchConsumer);
}
