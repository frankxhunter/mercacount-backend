package com.mercacount.dto;

import com.mercacount.models.Product;
import org.springframework.data.domain.Page;

import java.util.List;

public final class CatalogDtos {
    private CatalogDtos() {
    }

    public record ProductResponse(Long id, String externalId, String name, String packaging, String category,
                                  int unitPriceCents, Integer referencePriceCents, String referenceFormat,
                                  String imageUrl) {
        public static ProductResponse from(Product p) {
            return new ProductResponse(p.getId(), p.getExternalId(), p.getName(), p.getPackaging(), p.getCategory(),
                    p.getUnitPriceCents(), p.getReferencePriceCents(), p.getReferenceFormat(), p.getImageUrl());
        }
    }

    public record ProductPage(List<ProductResponse> items, int page, int size, long total) {
        public static ProductPage from(Page<Product> page) {
            return new ProductPage(page.getContent().stream().map(ProductResponse::from).toList(),
                    page.getNumber(), page.getSize(), page.getTotalElements());
        }
    }
}
