package com.mercacount.services;

import com.mercacount.catalog.TextNormalizer;
import com.mercacount.catalog.mercadona.MercadonaCatalogProvider;
import com.mercacount.exceptions.BadRequestException;
import com.mercacount.exceptions.CatalogUnavailableException;
import com.mercacount.exceptions.ResourceNotFoundException;
import com.mercacount.models.Product;
import com.mercacount.models.User;
import com.mercacount.models.Warehouse;
import com.mercacount.repositories.ProductRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

@Service
public class CatalogService {

    static final int MAX_PAGE_SIZE = 50;
    static final String DEFAULT_STORE = MercadonaCatalogProvider.STORE_ID;

    private final WarehouseService warehouseService;
    private final ProductRepository products;

    public CatalogService(WarehouseService warehouseService, ProductRepository products) {
        this.warehouseService = warehouseService;
        this.products = products;
    }

    public Page<Product> search(User user, String query, int page, int size) {
        Warehouse w = warehouseFor(user);
        String q = TextNormalizer.normalize(query);
        if (q.isEmpty()) {
            PageRequest pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), MAX_PAGE_SIZE),
                    Sort.by("name"));
            return products.findByWarehouseIdAndActiveTrue(w.getId(), pageable);
        }
        PageRequest pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), MAX_PAGE_SIZE));
        return products.searchRanked(w.getId(), q, pageable);
    }

    public Product get(User user, Long productId) {
        Warehouse w = warehouseFor(user);
        return products.findByIdAndWarehouseId(productId, w.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
    }

    private Warehouse warehouseFor(User user) {
        if (user.getPostalCode() == null) {
            throw new BadRequestException("Set your postal code first");
        }
        Warehouse w = warehouseService.forPostalCode(DEFAULT_STORE, user.getPostalCode());
        if (w.getLastSyncFinishedAt() == null) {
            throw new CatalogUnavailableException("The catalog for your area is being downloaded; try again in a few minutes");
        }
        return w;
    }
}
