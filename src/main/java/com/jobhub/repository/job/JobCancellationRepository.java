package com.jobhub.repository.job;

import com.jobhub.entity.job.JobCancellation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface JobCancellationRepository extends JpaRepository<JobCancellation, Long> {
    Optional<JobCancellation> findByJobId(Long jobId);

    /** Provider cancellations plus auto-cancels that charged this provider a no-show penalty; waived ones excluded. */
    @org.springframework.data.jpa.repository.Query("select count(c) from JobCancellation c where c.createdAt >= :since"
            + " and c.penaltyWaived = false and ((c.cancelledBy = 'PROVIDER' and c.cancelledByUserId = :userId)"
            + " or (c.cancelledBy = 'SYSTEM' and c.penaltyId in"
            + " (select p.penaltyId from ProviderPenalty p where p.providerUserId = :userId)))")
    long countProviderCancellationsSince(@org.springframework.data.repository.query.Param("userId") Long providerUserId,
                                         @org.springframework.data.repository.query.Param("since") java.time.LocalDateTime since);
}
