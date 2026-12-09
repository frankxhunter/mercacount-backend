package com.mercacount.repositories;

import com.mercacount.models.Invitation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface InvitationRepository extends JpaRepository<Invitation, Long> {

    Optional<Invitation> findByCode(String code);

    List<Invitation> findByListIdAndRevokedFalseAndExpiresAtAfter(Long listId, Instant now);
}
