package com.mercacount.repositories;

import com.mercacount.models.ShoppingList;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Set;

public interface ShoppingListRepository extends JpaRepository<ShoppingList, Long> {
    @Query("select count(i) from Item i where i.listId = :id and i.product.warehouse.store not in :stores")
    long incompatibleItems(@Param("id") Long id, @Param("stores") java.util.List<String> stores);

    @Query(value = "select id from shopping_lists where id = :id for update", nativeQuery = true)
    Long lockList(@Param("id") Long id);

    @Query("select m.list from ListMember m where m.user.id = :userId order by m.list.createdAt desc")
    List<ShoppingList> findAllByMember(@Param("userId") Long userId);

    @Query("select distinct m.list.emoji from ListMember m where m.user.id = :userId and m.list.emoji is not null")
    Set<String> findEmojisByMember(@Param("userId") Long userId);
}
