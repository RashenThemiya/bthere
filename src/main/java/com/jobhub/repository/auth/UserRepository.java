package com.jobhub.repository.auth;

import com.jobhub.entity.auth.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long>, JpaSpecificationExecutor<User> {
    // Resolve scalar IDs before locking so the persistence context cannot cache a stale credential.
    @org.springframework.data.jpa.repository.Query("select distinct u.userId from User u where u.username=:identifier or u.email=:identifier or (u.phoneNumber=:identifier and u.phoneVerified=true)")
    java.util.List<Long> findLoginIdentityIds(@org.springframework.data.repository.query.Param("identifier") String identifier);
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select u from User u where u.userId = :id")
    Optional<User> lockById(@org.springframework.data.repository.query.Param("id") Long id);

    Optional<User> findByUsername(String username);

    Optional<User> findByEmail(String email);

    Optional<User> findByPhoneNumber(String phoneNumber);

    boolean existsByUsername(String username);

    boolean existsByEmail(String email);

    boolean existsByPhoneNumber(String phoneNumber);

    long countByStatus(String status);
}
