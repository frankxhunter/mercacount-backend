package com.mercacount.repositories;

import com.mercacount.models.PostalCodeWarehouse;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface PostalCodeWarehouseRepository extends JpaRepository<PostalCodeWarehouse, Long> {

    Optional<PostalCodeWarehouse> findByStoreAndPostalCode(String store, String postalCode);
}
