package com.mercacount.repositories;

import com.mercacount.dto.CatalogDtos.SearchResult;
import com.mercacount.dto.CatalogDtos.ProductResponse;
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

    String ELIGIBLE = """
            WHERE p.warehouse_id IN (:warehouseId)
              AND p.active = TRUE
              AND (w.store <> 'lidl' OR (p.unit_price_cents > 0 AND (p.image_url LIKE 'https://mam.cdn.schwarz/m/%' OR p.image_url LIKE 'https://www.lidl.es/assets/gcp%')))
              AND (p.valid_until IS NULL OR p.valid_until > CURRENT_TIMESTAMP)
            """;

    // A comparison does not need purchase history. Only fetch the source rows and destination catalogs.
    @Query(value = """
            SELECT p.id, p.external_id, p.name, p.packaging, p.category, p.unit_price_cents,
                   p.reference_price_cents, p.reference_format, p.image_url, w.store, w.code, p.last_synced_at, p.valid_until
            FROM products p JOIN warehouses w ON w.id = p.warehouse_id
            """ + ELIGIBLE + """
              AND p.unit_price_cents > 0
              AND (p.warehouse_id IN (:targets) OR p.id IN (:sources))
            """, nativeQuery = true)
    List<ProductResponse> comparisonProducts(@Param("warehouseId") Collection<Long> warehouseIds,
                                            @Param("targets") Collection<Long> targets,
                                            @Param("sources") Collection<Long> sources);

    String AVAILABLE = """
            SELECT p.id, p.external_id, p.name, p.packaging, p.category,
                   p.unit_price_cents,
                   p.reference_price_cents, p.reference_format, p.image_url,
                   CASE WHEN history.product_id IS NULL THEN FALSE ELSE TRUE END AS favorite, w.store, COALESCE(history.purchases, 0), FALSE AS related,
                   w.code, p.last_synced_at, p.valid_until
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
            """ + ELIGIBLE;

    @Query(value = AVAILABLE + """
              AND (:favoritesOnly = FALSE OR history.product_id IS NOT NULL)
              AND p.unit_price_cents > 0 AND p.search_name LIKE concat('%', :term, '%')
              AND NOT EXISTS (SELECT 1 FROM products local JOIN warehouses lw ON lw.id = local.warehouse_id
                              WHERE local.warehouse_id = :home AND local.external_id = p.external_id
                              AND local.active AND (local.valid_until IS NULL OR local.valid_until > CURRENT_TIMESTAMP)
                              AND (lw.store <> 'lidl' OR (local.unit_price_cents > 0 AND
                                   (local.image_url LIKE 'https://mam.cdn.schwarz/m/%' OR local.image_url LIKE 'https://www.lidl.es/assets/gcp%'))))
            """, nativeQuery = true)
    List<SearchResult> nearby(@Param("warehouseId") Long warehouse, @Param("home") Long home, @Param("term") String term,
                              @Param("userId") long userId, @Param("favoritesOnly") boolean favoritesOnly);

    @Query(value = AVAILABLE, nativeQuery = true)
    List<SearchResult> candidates(@Param("warehouseId") Collection<Long> warehouseId, @Param("userId") long userId);

    @Query(value = AVAILABLE + """
              AND (:suggestions = FALSE OR history.purchases > 0)
            ORDER BY CASE WHEN :suggestions THEN history.purchases END DESC,
                     favorite DESC, p.name, p.id
            """, countQuery = """
            SELECT COUNT(*)
            FROM products p JOIN warehouses w ON w.id = p.warehouse_id
            WHERE p.warehouse_id IN (:warehouseId)
              AND p.active = TRUE
              AND (w.store <> 'lidl' OR (p.unit_price_cents > 0 AND (p.image_url LIKE 'https://mam.cdn.schwarz/m/%' OR p.image_url LIKE 'https://www.lidl.es/assets/gcp%')))
              AND (p.valid_until IS NULL OR p.valid_until > CURRENT_TIMESTAMP)
              AND (:suggestions = FALSE OR EXISTS (
                  SELECT 1 FROM order_lines l
                  JOIN orders o ON o.id = l.order_id
                  JOIN list_members m ON m.list_id = o.list_id AND m.user_id = :userId
                  JOIN order_line_participants a ON a.order_line_id = l.id AND a.user_id = :userId
                  WHERE l.product_id = p.id
              ))
            """, nativeQuery = true)
    Page<SearchResult> browse(@Param("warehouseId") Collection<Long> warehouseId, @Param("userId") long userId,
                                    @Param("suggestions") boolean suggestions, Pageable pageable);

    default Page<SearchResult> searchRanked(Collection<Long> ids, long user, String query, boolean suggestions, Pageable page) {
        if (query.isBlank()) return browse(ids, user, suggestions, page);
        return new com.mercacount.catalog.ProductSearch(query).rank(candidates(ids, user), page, name -> 0, java.util.Map.of());
    }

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
