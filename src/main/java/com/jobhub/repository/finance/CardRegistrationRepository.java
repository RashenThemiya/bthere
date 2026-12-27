package com.jobhub.repository.finance;

import com.jobhub.entity.finance.CardRegistration;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface CardRegistrationRepository extends JpaRepository<CardRegistration, Long> {
    Optional<CardRegistration> findByRegistrationIdAndUserId(Long registrationId, Long userId);
    Optional<CardRegistration> findByUserIdAndIdempotencyKey(Long userId, String idempotencyKey);
    Optional<CardRegistration> findFirstByUserIdAndStatusAndExpiresAtAfterOrderByRegistrationIdDesc(Long userId, String status, Instant after);
    Optional<CardRegistration> findByGenieTransactionId(String genieTransactionId);
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from CardRegistration r where r.registrationId=:id")
    Optional<CardRegistration> lockById(@Param("id") Long id);
    @Query("select r.registrationId from CardRegistration r where r.status='PENDING' and r.expiresAt<:before order by r.registrationId")
    List<Long> expiredIds(@Param("before") Instant before, Pageable page);
}
