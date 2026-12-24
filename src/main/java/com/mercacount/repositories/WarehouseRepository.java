package com.mercacount.repositories;

import com.mercacount.models.Warehouse;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface WarehouseRepository extends JpaRepository<Warehouse, Long> {

    @org.springframework.data.jpa.repository.Query(value = "select id from warehouses where id = ?1 for update", nativeQuery = true)
    Long lockForCatalog(Long warehouseId);

    Optional<Warehouse> findByStoreAndCode(String store, String code);
}
