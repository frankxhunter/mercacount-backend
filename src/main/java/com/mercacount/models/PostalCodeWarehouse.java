package com.mercacount.models;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "postal_code_warehouses", uniqueConstraints = @UniqueConstraint(columnNames = {"store", "postal_code"}))
public class PostalCodeWarehouse {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 30)
    private String store;

    @Column(name = "postal_code", nullable = false, length = 5)
    private String postalCode;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "warehouse_id")
    private Warehouse warehouse;

    @Column(nullable = false)
    private Instant resolvedAt;
}
