package com.jobhub.repository.job;

import com.jobhub.entity.job.Job;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Collection;
import java.time.LocalDateTime;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface JobRepository extends JpaRepository<Job, Long>, org.springframework.data.jpa.repository.JpaSpecificationExecutor<Job> {
    @Query("select j.jobStatus, count(j) from Job j group by j.jobStatus")
    List<Object[]> monitorStatusCounts();
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from Job j where j.jobId = :id")
    java.util.Optional<Job> lockPaymentJob(@Param("id") Long id);
    /** Auto-cancel candidates in one market: paid, CONFIRMED, never started, booked start already passed. */
    @Query("""
            select j.jobId from Job j where j.marketId = :marketId and j.jobStatus = 'CONFIRMED'
            and j.actualStartDatetime is null and j.startDatetime <= :localNow and j.startDatetime >= :localFrom
            and ((j.paymentMethod = 'CARD' and j.paymentStatus = 'PAID')
                 or (j.paymentMethod = 'WALLET' and j.paymentStatus = 'RESERVED'))
            and exists (select r.requestId from BookingRequest r where r.jobId = j.jobId and r.status = 'CONFIRMED')
            order by j.startDatetime asc
            """)
    List<Long> findAutoCancelCandidates(@Param("marketId") Long marketId, @Param("localFrom") LocalDateTime localFrom,
                                        @Param("localNow") LocalDateTime localNow, org.springframework.data.domain.Pageable page);
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select j from Job j where j.jobStatus not in :excluded
            and j.startDatetime < :endTime and j.expectedEndDatetime > :startTime
            and (j.assignedServiceProviderId = :providerId or exists
                (select a.jobProviderAssignmentId from JobProviderAssignment a
                 where a.jobId = j.jobId and a.serviceProviderId = :providerId
                 and a.status = 'ASSIGNED'))
            """)
    List<Job> findLockedReservedOverlaps(@Param("providerId") Long providerId,
            @Param("startTime") LocalDateTime startTime, @Param("endTime") LocalDateTime endTime,
            @Param("excluded") Collection<String> excluded);
    @Query("""
            select j from Job j where j.jobStatus not in :excluded
            and j.startDatetime < :endTime and j.expectedEndDatetime > :startTime
            and (j.assignedServiceProviderId = :providerId or exists
                (select a.jobProviderAssignmentId from JobProviderAssignment a
                 where a.jobId = j.jobId and a.serviceProviderId = :providerId
                 and a.status = 'ASSIGNED'))
            """)
    List<Job> findReservedOverlaps(@Param("providerId") Long providerId,
            @Param("startTime") LocalDateTime startTime, @Param("endTime") LocalDateTime endTime,
            @Param("excluded") Collection<String> excluded);
    long countByJobStatus(String status);
    List<Job> findAllByCustomerIdOrderByCreatedAtDesc(Long customerId);
    List<Job> findTop50ByCustomerIdAndJobStatusInOrderByUpdatedAtDesc(Long customerId, Collection<String> statuses);

    /** Bookings where the provider is the primary provider or an active team member. */
    @Query("""
            select j from Job j
            where j.jobStatus in :statuses
              and (j.assignedServiceProviderId = :providerId
                   or exists (select a.jobProviderAssignmentId from JobProviderAssignment a
                              where a.jobId = j.jobId and a.serviceProviderId = :providerId
                                and (a.status is null or a.status not in :inactiveAssignments)))
            order by j.updatedAt desc
            """)
    List<Job> findChatJobsForProvider(@Param("providerId") Long providerId,
                                      @Param("statuses") Collection<String> statuses,
                                      @Param("inactiveAssignments") Collection<String> inactiveAssignments,
                                      org.springframework.data.domain.Pageable pageable);

    /**
     * Provider booking recovery list: primary provider or active team member (inactive assignments excluded),
     * newest job first, keyset-paged by jobId (beforeJobId = Long.MAX_VALUE for the first page).
     */
    @Query("""
            select j from Job j
            where j.jobStatus in :statuses and j.jobId < :beforeJobId
              and (j.assignedServiceProviderId = :providerId
                   or exists (select a.jobProviderAssignmentId from JobProviderAssignment a
                              where a.jobId = j.jobId and a.serviceProviderId = :providerId
                                and (a.status is null or a.status not in :inactiveAssignments)))
            order by j.jobId desc
            """)
    List<Job> findProviderBookings(@Param("providerId") Long providerId,
                                   @Param("statuses") Collection<String> statuses,
                                   @Param("inactiveAssignments") Collection<String> inactiveAssignments,
                                   @Param("beforeJobId") Long beforeJobId,
                                   org.springframework.data.domain.Pageable pageable);

    /**
     * {@link #findProviderBookings} restricted to bookings whose market-local start is in
     * [startFrom, startBefore). Job.startDatetime is stored market-local, so no timezone conversion is needed.
     */
    @Query("""
            select j from Job j
            where j.jobStatus in :statuses and j.jobId < :beforeJobId
              and j.startDatetime >= :startFrom and j.startDatetime < :startBefore
              and (j.assignedServiceProviderId = :providerId
                   or exists (select a.jobProviderAssignmentId from JobProviderAssignment a
                              where a.jobId = j.jobId and a.serviceProviderId = :providerId
                                and (a.status is null or a.status not in :inactiveAssignments)))
            order by j.jobId desc
            """)
    List<Job> findProviderBookingsStartingBetween(@Param("providerId") Long providerId,
                                                  @Param("statuses") Collection<String> statuses,
                                                  @Param("inactiveAssignments") Collection<String> inactiveAssignments,
                                                  @Param("beforeJobId") Long beforeJobId,
                                                  @Param("startFrom") LocalDateTime startFrom,
                                                  @Param("startBefore") LocalDateTime startBefore,
                                                  org.springframework.data.domain.Pageable pageable);

    /** Same access rule as {@link #findProviderBookings}, for one booking. */
    @Query("""
            select case when count(j) > 0 then true else false end from Job j
            where j.jobId = :jobId
              and (j.assignedServiceProviderId = :providerId
                   or exists (select a.jobProviderAssignmentId from JobProviderAssignment a
                              where a.jobId = j.jobId and a.serviceProviderId = :providerId
                                and (a.status is null or a.status not in :inactiveAssignments)))
            """)
    boolean providerCanView(@Param("jobId") Long jobId, @Param("providerId") Long providerId,
                            @Param("inactiveAssignments") Collection<String> inactiveAssignments);

    /**
     * Provider profile "Completed bookings": distinct COMPLETED jobs where the provider is the assigned (primary)
     * provider or an active team member, across every service, market and date. An extension (a booking request
     * with extendsJobId) is part of the booking it extends, so its job is not counted on its own.
     */
    @Query("""
            select count(j) from Job j
            where j.jobStatus = 'COMPLETED'
              and (j.assignedServiceProviderId = :providerId
                   or exists (select a.jobProviderAssignmentId from JobProviderAssignment a
                              where a.jobId = j.jobId and a.serviceProviderId = :providerId
                                and (a.status is null or a.status not in :inactiveAssignments)))
              and not exists (select r.requestId from BookingRequest r
                              where r.jobId = j.jobId and r.extendsJobId is not null)
            """)
    long countCompletedForProvider(@Param("providerId") Long providerId,
                                   @Param("inactiveAssignments") Collection<String> inactiveAssignments);

    long countBySchedulingModel(String schedulingModel);
    long countByFulfillmentModel(String fulfillmentModel);

    @Query("""
            select count(j) from Job j
            where j.assignedServiceProviderId = :providerId and j.serviceOptionId = :optionId
              and j.jobStatus not in :excludedStatuses
              and j.startDatetime < :endTime and j.expectedEndDatetime > :startTime
            """)
    long countPrimaryOverlapping(@Param("providerId") Long providerId,
                                 @Param("optionId") Long optionId,
                                 @Param("startTime") LocalDateTime startTime,
                                 @Param("endTime") LocalDateTime endTime,
                                 @Param("excludedStatuses") Collection<String> excludedStatuses);

    @Query("""
            select count(j) from Job j
            where j.assignedServiceProviderId = :providerId
              and j.serviceProviderTypeId = :serviceTypeId
              and j.jobStatus not in :excludedStatuses
              and j.startDatetime < :endTime and j.expectedEndDatetime > :startTime
            """)
    long countProviderServiceOverlapping(@Param("providerId") Long providerId,
                                         @Param("serviceTypeId") Long serviceTypeId,
                                         @Param("startTime") LocalDateTime startTime,
                                         @Param("endTime") LocalDateTime endTime,
                                         @Param("excludedStatuses") Collection<String> excludedStatuses);

    @Query("""
            select count(j) from Job j
            where j.assignedServiceProviderId = :providerId and j.serviceOptionId = :optionId
              and j.providerLocationId = :locationId and j.jobStatus not in :excludedStatuses
              and j.startDatetime < :endTime and j.expectedEndDatetime > :startTime
            """)
    long countLocationOverlapping(@Param("providerId") Long providerId,
                                  @Param("optionId") Long optionId,
                                  @Param("locationId") Long locationId,
                                  @Param("startTime") LocalDateTime startTime,
                                  @Param("endTime") LocalDateTime endTime,
                                  @Param("excludedStatuses") Collection<String> excludedStatuses);
}
