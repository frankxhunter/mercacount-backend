package com.mercacount.repositories;

import com.mercacount.models.ShoppingList;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface ShoppingListRepository extends JpaRepository<ShoppingList, Long> {
    @Query(value = "select id from shopping_lists where id = :id for update", nativeQuery = true)
    Long lockList(@Param("id") Long id);

    @Query("select m.list from ListMember m where m.user.id = :userId order by m.list.createdAt desc")
    List<ShoppingList> findAllByMember(@Param("userId") Long userId);
}
