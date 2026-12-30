package com.jobhub.repository.job;

import com.jobhub.entity.job.BookingRequest;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import java.util.*;

public interface BookingRequestRepository extends JpaRepository<BookingRequest, Long>, org.springframework.data.jpa.repository.JpaSpecificationExecutor<BookingRequest> {
    List<BookingRequest> findAllByJobIdIn(Collection<Long> jobIds);
    /** Customer profile overview: requests still looking for a provider (no job yet). */
    List<BookingRequest> findAllByUserIdAndStatusOrderByCreatedAtDesc(Long userId, String status);
    /** Customer booking-request list ("View all"); sort comes from the Pageable. */
    org.springframework.data.domain.Page<BookingRequest> findAllByUserId(Long userId, org.springframework.data.domain.Pageable pageable);
    org.springframework.data.domain.Page<BookingRequest> findAllByUserIdAndStatusIn(Long userId, Collection<String> statuses,
            org.springframework.data.domain.Pageable pageable);
    @Query("select r.status, count(r) from BookingRequest r group by r.status")
    List<Object[]> monitorStatusCounts();
    @Query("select r.paymentStatus, count(r) from BookingRequest r group by r.paymentStatus")
    List<Object[]> monitorPaymentCounts();
    @Query("select r.settlementStatus, count(r) from BookingRequest r group by r.settlementStatus")
    List<Object[]> monitorSettlementCounts();
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from BookingRequest r where r.requestId = :id")
    Optional<BookingRequest> lockById(@Param("id") Long id);
    List<BookingRequest> findByUserIdAndStatusInAndRequestIdGreaterThanOrderByRequestIdAsc(Long userId, Collection<String> statuses,
            Long afterRequestId, org.springframework.data.domain.Pageable pageable);
    List<BookingRequest> findAllByUserIdAndRequestIdIn(Long userId, Collection<Long> requestIds);
    Optional<BookingRequest> findByUserIdAndIdempotencyKey(Long userId, String key);
    boolean existsByUserIdAndOptionIdAndStatusIn(Long userId,Long optionId,Collection<String> statuses);
    List<BookingRequest> findAllByExtendsJobIdOrderByRequestIdAsc(Long extendsJobId);
    @Query("select r.requestId from BookingRequest r where r.extendsJobId is not null and r.status in :statuses order by r.requestId")
    List<Long> findExtensionIdsByStatusIn(@Param("statuses") Collection<String> statuses);
    Optional<BookingRequest> findByPaymentOrderId(String orderId);
    @Query("select r.requestId from BookingRequest r where r.paymentOrderId = :orderId")
    Optional<Long> findIdByPaymentOrderId(@Param("orderId") String orderId);
    Optional<BookingRequest> findByJobId(Long jobId);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from BookingRequest r where r.jobId = :jobId")
    Optional<BookingRequest> lockByJobId(@Param("jobId") Long jobId);
    @Modifying
    @Query("update BookingRequest r set r.autoCancelRetryAt = :until, r.version = r.version + 1 where r.jobId = :jobId and (r.autoCancelRetryAt is null or r.autoCancelRetryAt <= :now)")
    int claimAutoCancel(@Param("jobId") Long jobId, @Param("now") java.time.Instant now, @Param("until") java.time.Instant until);
    @Modifying
    @Query("update BookingRequest r set r.autoCancelRetryAt = null, r.version = r.version + 1 where r.jobId = :jobId and r.autoCancelRetryAt = :leaseUntil")
    int releaseAutoCancel(@Param("jobId") Long jobId, @Param("leaseUntil") java.time.Instant leaseUntil);
    @Query("""
        select r from BookingRequest r where
        (r.status='MATCHING' and (r.expiresAt <= :now or exists
          (select o.offerId from BookingOffer o where o.requestId=r.requestId and o.status='PENDING' and o.expiresAt <= :now)))
        or (r.status='AWAITING_CUSTOMER_CONFIRMATION' and r.confirmationExpiresAt <= :now)
        or (r.status in ('PAYMENT_PENDING','PAYMENT_RECONCILIATION') and r.paymentStartedAt <= :paymentThreshold)
        order by r.requestId asc
        """)
    List<BookingRequest> findDue(@Param("now") java.time.Instant now,
            @Param("paymentThreshold") java.time.Instant paymentThreshold, org.springframework.data.domain.Pageable pageable);
}
