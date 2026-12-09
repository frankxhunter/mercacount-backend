package com.mercacount.repositories;

import com.mercacount.models.RefreshToken;
import com.mercacount.models.User;
import org.springframework.data.repository.CrudRepository;

import java.util.Optional;

public interface RefreshTokenRepository extends CrudRepository<RefreshToken, Long> {

    Optional<RefreshToken> findByTokenId(String tokenId);

    void deleteByUser(User user);
}
