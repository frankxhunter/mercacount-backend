package com.mercacount.models;

import com.mercacount.catalog.ProductData;
import com.mercacount.catalog.TextNormalizer;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "products", uniqueConstraints = @UniqueConstraint(columnNames = {"warehouse_id", "external_id"}))
public class Product {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "warehouse_id")
    private Warehouse warehouse;

    @Column(name = "external_id", nullable = false, length = 30)
    private String externalId;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String searchName;

    private Instant validUntil;
    private String packaging;
    private String category;

    @Column(nullable = false)
    private int unitPriceCents;

    private Integer referencePriceCents;

    @Column(length = 20)
    private String referenceFormat;

    @Column(length = 512)
    private String imageUrl;

    @Column(nullable = false)
    private boolean active = true;

    @Column(nullable = false)
    private Instant lastSyncedAt;

    /** Los productos sin precio vigente se pueden añadir y se valoran al cerrar la compra. */
    public int getUnitPriceCents() {
        return validUntil != null && !Instant.now().isBefore(validUntil) ? 0 : unitPriceCents;
    }

    public Product(Warehouse warehouse, String externalId) {
        this.warehouse = warehouse;
        this.externalId = externalId;
    }

    /** Copia los datos de la tienda y reactiva el producto si había desaparecido. */
    public void apply(ProductData d, Instant syncTime) {
        Instant limit = syncTime.plus(java.time.Duration.ofHours("dia".equals(warehouse.getStore()) ? 24 : 48));
        this.validUntil = d.validUntil() != null && d.validUntil().isBefore(limit) ? d.validUntil() : limit;
        this.name = d.name();
        this.searchName = TextNormalizer.normalize(d.name());
        this.packaging = d.packaging();
        this.category = d.category();
        this.unitPriceCents = d.unitPriceCents();
        this.referencePriceCents = d.referencePriceCents();
        this.referenceFormat = d.referenceFormat();
        this.imageUrl = d.imageUrl();
        this.active = true;
        this.lastSyncedAt = syncTime;
    }
}
