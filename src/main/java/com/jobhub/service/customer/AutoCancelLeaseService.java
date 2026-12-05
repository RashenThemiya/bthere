package com.jobhub.service.customer;

import com.jobhub.repository.job.BookingRequestRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/** A database lease prevents every application instance retrying the same failed cancellation. */
@Service
@RequiredArgsConstructor
public class AutoCancelLeaseService {
    private final BookingRequestRepository requests;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean claim(Long jobId, Instant now, Instant until) {
        return requests.claimAutoCancel(jobId, now, until) == 1;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void release(Long jobId, Instant until) {
        requests.releaseAutoCancel(jobId, until);
    }
}
