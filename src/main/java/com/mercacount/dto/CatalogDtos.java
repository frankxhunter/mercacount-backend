package com.mercacount.dto;

import com.mercacount.models.Product;
import org.springframework.data.domain.Page;

import java.util.List;
import java.util.Map;
import com.mercacount.catalog.PackSize;

public final class CatalogDtos {
    private CatalogDtos() {
    }

    public record ProductResponse(Long id, String externalId, String name, String packaging, String category,
                                  int unitPriceCents, Integer referencePriceCents, String referenceFormat,
                                  String imageUrl, String store, String warehouseCode,
                                  java.time.Instant consultedAt, java.time.Instant validUntil) {
        public ProductResponse(Long id, String externalId, String name, String packaging, String category,
                               int price, Integer reference, String format, String image, String store) {
            this(id, externalId, name, packaging, category, price, reference, format, image, store, null, null, null);
        }
        public static ProductResponse from(Product p) {
            return new ProductResponse(p.getId(), p.getExternalId(), p.getName(), p.getPackaging(), p.getCategory(),
                    p.getUnitPriceCents(), p.getReferencePriceCents(), p.getReferenceFormat(), p.getImageUrl(), p.getWarehouse().getStore(),
                    p.getWarehouse().getCode(), p.getLastSyncedAt(), p.getValidUntil());
        }
    }

    public record SearchResult(Long id, String externalId, String name, String packaging, String category,
                               int unitPriceCents, Integer referencePriceCents, String referenceFormat,
                               String imageUrl, boolean favorite, String store,
                               @com.fasterxml.jackson.annotation.JsonIgnore Long purchases, boolean related,
                               String warehouseCode, java.time.Instant consultedAt, java.time.Instant validUntil) {
        public SearchResult asRelated() {
            return new SearchResult(id, externalId, name, packaging, category, unitPriceCents,
                    referencePriceCents, referenceFormat, imageUrl, favorite, store, purchases, true,
                    warehouseCode, consultedAt, validUntil);
        }
    }

    public record NearbyOffer(SearchResult product, String nearbyCode, String nearbyName, double distanceKm) {}

    public record ComparisonPrice(PackSize size, int quantity, long totalCents, int perUnitCents) {}

    public record ProductPage(List<SearchResult> items, int page, int size, long total, String lidlStore, List<NearbyOffer> nearbyFavorites, String diaWarning,
                              @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                              Map<Long, ComparisonPrice> comparisonPrices) {
        public static ProductPage from(Page<SearchResult> page, String lidlStore, List<NearbyOffer> favorites, String diaWarning, Map<Long, ComparisonPrice> prices) {
            return new ProductPage(page.getContent(),
                    page.getNumber(), page.getSize(), page.getTotalElements(), lidlStore, favorites, diaWarning, prices);
        }
    }
}
