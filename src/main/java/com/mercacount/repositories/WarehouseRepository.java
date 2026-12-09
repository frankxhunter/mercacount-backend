package com.mercacount.repositories;

import com.mercacount.models.Warehouse;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface WarehouseRepository extends JpaRepository<Warehouse, Long> {

    Optional<Warehouse> findByStoreAndCode(String store, String code);
}
