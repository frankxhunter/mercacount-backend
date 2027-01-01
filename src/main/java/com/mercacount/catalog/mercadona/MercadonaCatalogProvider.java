package com.mercacount.catalog.mercadona;

import com.fasterxml.jackson.databind.JsonNode;
import com.mercacount.catalog.CatalogProvider;
import com.mercacount.catalog.ProductData;
import com.mercacount.exceptions.CatalogUnavailableException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

@Component
public class MercadonaCatalogProvider implements CatalogProvider {

    public static final String STORE_ID = "mercadona";

    private final MercadonaClient client;
    private final long requestDelayMs;

    MercadonaCatalogProvider(MercadonaClient client, @Value("${mercadona.request-delay-ms}") long requestDelayMs) {
        this.client = client;
        this.requestDelayMs = requestDelayMs;
    }

    @Override
    public String storeId() {
        return STORE_ID;
    }

    @Override
    public Optional<String> resolveWarehouse(String postalCode) {
        return client.warehouseForPostalCode(postalCode);
    }

    @Override
    public void fetchCatalog(String warehouseCode, Consumer<List<ProductData>> batchConsumer) {
        JsonNode tree = client.categories(warehouseCode);
        JsonNode topLevel = tree.path("results");
        if (!topLevel.isArray() || topLevel.isEmpty()) {
            // p. ej. un almacén que existe pero responde sin catálogo
            throw new CatalogUnavailableException("Empty category tree for warehouse " + warehouseCode);
        }
        for (JsonNode top : topLevel) {
            if (!top.path("categories").isArray()) throw new CatalogUnavailableException("Invalid category tree");
            for (JsonNode sub : top.path("categories")) {
                JsonNode category = client.category(sub.path("id").asInt(), warehouseCode);
                if (!category.path("categories").isArray())
                    throw new CatalogUnavailableException("Invalid Mercadona category");
                List<ProductData> batch = new ArrayList<>();
                for (JsonNode group : category.path("categories")) {
                    if (!group.path("products").isArray())
                        throw new CatalogUnavailableException("Invalid Mercadona product group");
                    String groupName = group.path("name").asText(null);
                    for (JsonNode product : group.path("products")) {
                        ProductData data = MercadonaProductMapper.fromJson(product, groupName);
                        if (data != null) {
                            batch.add(data);
                        }
                    }
                }
                if (!batch.isEmpty()) {
                    batchConsumer.accept(batch);
                }
                pause();
            }
        }
    }

    private void pause() {
        try {
            Thread.sleep(requestDelayMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
