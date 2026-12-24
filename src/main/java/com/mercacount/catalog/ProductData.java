package com.mercacount.catalog;

/** Producto de una tienda, ya normalizado (importes en céntimos). Es lo único que el núcleo conoce del catálogo externo. */
public record ProductData(
        String externalId,
        String name,
        String packaging,
        String category,
        int unitPriceCents,
        Integer referencePriceCents,
        String referenceFormat,
        String imageUrl,
        java.time.Instant validUntil) {
    public ProductData(String externalId, String name, String packaging, String category, int unitPriceCents,
                       Integer referencePriceCents, String referenceFormat, String imageUrl) {
        this(externalId, name, packaging, category, unitPriceCents, referencePriceCents, referenceFormat, imageUrl, null);
    }
}
