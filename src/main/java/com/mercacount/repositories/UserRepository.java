package com.mercacount.repositories;

import com.mercacount.models.User;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface UserRepository extends CrudRepository<User, Long> {
    Optional<User> findByEmail(String email);

    @Query(value = "select id from users where id = :id for key share", nativeQuery = true)
    Optional<Long> lockForIntegration(@Param("id") long id);
}
