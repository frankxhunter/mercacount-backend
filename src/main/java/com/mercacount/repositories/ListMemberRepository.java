package com.mercacount.repositories;

import com.mercacount.models.ListMember;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ListMemberRepository extends JpaRepository<ListMember, Long> {

    boolean existsByListIdAndUserId(Long listId, Long userId);

    Optional<ListMember> findByListIdAndUserId(Long listId, Long userId);

    long countByListId(Long listId);

    @Query("select m from ListMember m join fetch m.user where m.list.id = :listId order by m.joinedAt, m.id")
    List<ListMember> findAllByList(@Param("listId") Long listId);
}
