package com.mercacount.repositories;

import com.mercacount.models.Item;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface ItemRepository extends JpaRepository<Item, Long> {

    List<Item> findAllByListIdOrderByCreatedAtDescIdDesc(Long listId);

    Optional<Item> findByIdAndListId(Long id, Long listId);

    List<Item> findAllByListIdAndStateAndNextAppearanceLessThanEqual(Long listId, String state, Instant now);
}
