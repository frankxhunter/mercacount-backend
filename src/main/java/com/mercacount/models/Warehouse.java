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
@Table(name = "warehouses", uniqueConstraints = @UniqueConstraint(columnNames = {"store", "code"}))
public class Warehouse {
    // Referencias puntuales sin una suscripción a la sincronización diaria.
    public static final String STATUS_PARTIAL = "PARTIAL";
    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_OK = "OK";
    public static final String STATUS_FAILED = "FAILED";
    /** Sincronización con muy pocos productos respecto a la anterior: no se desactiva nada. */
    public static final String STATUS_SUSPICIOUS = "SUSPICIOUS";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 30)
    private String store;

    @Column(nullable = false, length = 20)
    private String code;

    private Instant lastSyncStartedAt;
    private Instant lastSyncFinishedAt;

    @Column(length = 20)
    private String lastSyncStatus;

    @Column(nullable = false)
    private int productCount;

    public Warehouse(String store, String code) {
        this.store = store;
        this.code = code;
    }
}
