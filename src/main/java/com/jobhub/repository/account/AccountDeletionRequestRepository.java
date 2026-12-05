package com.jobhub.repository.account;

import com.jobhub.entity.account.AccountDeletionRequest;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface AccountDeletionRequestRepository extends JpaRepository<AccountDeletionRequest, Long> {
    Optional<AccountDeletionRequest> findFirstByUserIdOrderByRequestIdDesc(Long userId);

    boolean existsByUserIdAndStatus(Long userId, String status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from AccountDeletionRequest r where r.requestId = :id")
    Optional<AccountDeletionRequest> lockById(@Param("id") Long id);

    interface DueRequest {
        Long getRequestId();
        Long getUserId();
    }

    @Query("select r.requestId as requestId, r.userId as userId from AccountDeletionRequest r where r.status = 'PENDING' and r.scheduledFor <= :now order by coalesce(r.lastBlockedAt, r.scheduledFor) asc")
    List<DueRequest> findDueRequests(@Param("now") LocalDateTime now, Pageable page);
}
