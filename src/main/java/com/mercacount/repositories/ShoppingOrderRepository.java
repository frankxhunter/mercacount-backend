package com.mercacount.repositories;

import com.mercacount.models.ShoppingOrder;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ShoppingOrderRepository extends JpaRepository<ShoppingOrder, Long> {

    @EntityGraph(attributePaths = "lines")
    List<ShoppingOrder> findAllByListIdOrderByPurchaseDateDescCreatedAtDescIdDesc(Long listId);
}
