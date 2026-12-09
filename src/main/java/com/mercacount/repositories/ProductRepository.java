package com.mercacount.repositories;

import com.mercacount.models.Product;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ProductRepository extends JpaRepository<Product, Long> {

    List<Product> findByWarehouseIdAndExternalIdIn(Long warehouseId, Collection<String> externalIds);

    Page<Product> findByWarehouseIdAndActiveTrue(Long warehouseId, Pageable pageable);

    @Query(value = """
            SELECT p.*
            FROM products p
            WHERE p.warehouse_id = :warehouseId
              AND p.active = TRUE
              AND p.search_name LIKE '%' || :q || '%'
            ORDER BY LEAST(100, ROUND(
                        100.0 * CHAR_LENGTH(:q) / NULLIF(CHAR_LENGTH(p.search_name), 0)
                        + CASE
                            WHEN p.search_name = :q THEN 120
                            WHEN p.search_name LIKE :q || ' %' THEN 60
                            WHEN p.search_name LIKE :q || '%' THEN 20
                            WHEN p.search_name LIKE '% ' || :q || ' %' THEN 30
                            WHEN p.search_name LIKE '% ' || :q || '%' THEN 10
                            ELSE 0
                          END
                    )) DESC,
                     CHAR_LENGTH(p.search_name) ASC,
                     p.search_name ASC
            """, countQuery = """
            SELECT COUNT(*)
            FROM products p
            WHERE p.warehouse_id = :warehouseId
              AND p.active = TRUE
              AND p.search_name LIKE '%' || :q || '%'
            """, nativeQuery = true)
    Page<Product> searchRanked(@Param("warehouseId") Long warehouseId, @Param("q") String q, Pageable pageable);

    Optional<Product> findByIdAndWarehouseId(Long id, Long warehouseId);

    long countByWarehouseIdAndActiveTrue(Long warehouseId);

    @Modifying(clearAutomatically = true)
    @Query("update Product p set p.active = false where p.warehouse.id = :warehouseId and p.active = true and p.lastSyncedAt < :syncTime")
    int deactivateNotSeenSince(@Param("warehouseId") Long warehouseId, @Param("syncTime") Instant syncTime);
}
