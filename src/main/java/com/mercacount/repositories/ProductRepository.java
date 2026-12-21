package com.mercacount.repositories;

import com.mercacount.dto.CatalogDtos.SearchResult;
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

    @Query(value = """
            SELECT p.id, p.external_id, p.name, p.packaging, p.category, p.unit_price_cents,
                   p.reference_price_cents, p.reference_format, p.image_url,
                   CASE WHEN history.product_id IS NULL THEN FALSE ELSE TRUE END AS favorite
            FROM products p
            LEFT JOIN (
                SELECT i.product_id
                FROM items i
                JOIN list_members m ON m.list_id = i.list_id AND m.user_id = :userId
                WHERE i.added_by = :userId
                UNION
                SELECT l.product_id
                FROM orders o
                JOIN list_members m ON m.list_id = o.list_id AND m.user_id = :userId
                JOIN order_lines l ON l.order_id = o.id
                JOIN order_line_participants a ON a.order_line_id = l.id AND a.user_id = :userId
            ) history ON history.product_id = p.id
            WHERE p.warehouse_id = :warehouseId
              AND p.active = TRUE
              AND p.search_name LIKE '%' || :q || '%'
            ORDER BY favorite DESC,
                     CASE WHEN :q = '' THEN p.name END,
                     LEAST(100, ROUND(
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
                     p.search_name ASC, p.id ASC
            """, countQuery = """
            SELECT COUNT(*)
            FROM products p
            WHERE p.warehouse_id = :warehouseId
              AND p.active = TRUE
              AND p.search_name LIKE '%' || :q || '%'
            """, nativeQuery = true)
    Page<SearchResult> searchRanked(@Param("warehouseId") Long warehouseId, @Param("userId") long userId,
                                    @Param("q") String q, Pageable pageable);

    Optional<Product> findByIdAndWarehouseId(Long id, Long warehouseId);

    long countByWarehouseIdAndActiveTrue(Long warehouseId);

    @Modifying(clearAutomatically = true)
    @Query("update Product p set p.active = false where p.warehouse.id = :warehouseId and p.active = true and p.lastSyncedAt < :syncTime")
    int deactivateNotSeenSince(@Param("warehouseId") Long warehouseId, @Param("syncTime") Instant syncTime);
}
