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
            SELECT p.id, p.external_id, p.name, p.packaging, p.category,
                   p.unit_price_cents,
                   p.reference_price_cents, p.reference_format, p.image_url,
                   CASE WHEN history.product_id IS NULL THEN FALSE ELSE TRUE END AS favorite, w.store
            FROM products p JOIN warehouses w ON w.id = p.warehouse_id
            LEFT JOIN (
                SELECT events.product_id, COUNT(DISTINCT events.order_id) AS purchases
                FROM (
                    SELECT i.product_id, NULL AS order_id
                    FROM items i
                    JOIN list_members m ON m.list_id = i.list_id AND m.user_id = :userId
                    WHERE i.added_by = :userId
                    UNION ALL
                    SELECT l.product_id, o.id AS order_id
                    FROM orders o
                    JOIN list_members m ON m.list_id = o.list_id AND m.user_id = :userId
                    JOIN order_lines l ON l.order_id = o.id
                    JOIN order_line_participants a ON a.order_line_id = l.id AND a.user_id = :userId
                ) events
                GROUP BY events.product_id
            ) history ON history.product_id = p.id
            WHERE p.warehouse_id IN (:warehouseId)
              AND p.active = TRUE
              AND (w.store <> 'lidl' OR (p.unit_price_cents > 0 AND (p.image_url LIKE 'https://mam.cdn.schwarz/m/%' OR p.image_url LIKE 'https://www.lidl.es/assets/gcp%')))
              AND (p.valid_until IS NULL OR p.valid_until > CURRENT_TIMESTAMP)
              AND p.search_name LIKE '%' || :q || '%'
              AND (:suggestions = FALSE OR history.purchases > 0)
            ORDER BY CASE WHEN :suggestions THEN history.purchases END DESC,
                     favorite DESC,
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
            FROM products p JOIN warehouses w ON w.id = p.warehouse_id
            WHERE p.warehouse_id IN (:warehouseId)
              AND p.active = TRUE
              AND (w.store <> 'lidl' OR (p.unit_price_cents > 0 AND (p.image_url LIKE 'https://mam.cdn.schwarz/m/%' OR p.image_url LIKE 'https://www.lidl.es/assets/gcp%')))
              AND (p.valid_until IS NULL OR p.valid_until > CURRENT_TIMESTAMP)
              AND p.search_name LIKE '%' || :q || '%'
              AND (:suggestions = FALSE OR EXISTS (
                  SELECT 1 FROM order_lines l
                  JOIN orders o ON o.id = l.order_id
                  JOIN list_members m ON m.list_id = o.list_id AND m.user_id = :userId
                  JOIN order_line_participants a ON a.order_line_id = l.id AND a.user_id = :userId
                  WHERE l.product_id = p.id
              ))
            """, nativeQuery = true)
    Page<SearchResult> searchRanked(@Param("warehouseId") Collection<Long> warehouseId, @Param("userId") long userId,
                                    @Param("q") String q, @Param("suggestions") boolean suggestions, Pageable pageable);

    default Page<SearchResult> searchRanked(Collection<Long> ids, long user, String query, Pageable page) {
        return searchRanked(ids, user, query, false, page);
    }

    default Page<SearchResult> searchRanked(Long warehouse, long user, String query, Pageable page) {
        return searchRanked(List.of(warehouse), user, query, page);
    }

    long countByWarehouseIdAndActiveTrue(Long warehouseId);

    @Modifying(clearAutomatically = true)
    @Query("update Product p set p.active = false where p.warehouse.id = :warehouseId and p.active = true and p.lastSyncedAt < :syncTime")
    int deactivateNotSeenSince(@Param("warehouseId") Long warehouseId, @Param("syncTime") Instant syncTime);
}
