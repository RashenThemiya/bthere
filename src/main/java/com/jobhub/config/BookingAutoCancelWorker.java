package com.jobhub.config;

import com.jobhub.service.customer.AutoCancelRules;
import com.jobhub.service.customer.BookingAutoCancelService;
import com.jobhub.service.customer.AutoCancelLeaseService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Duration;
import java.time.Instant;

/** Cancels paid bookings the provider never started, once their auto-cancel time has passed. */
@Configuration
@RequiredArgsConstructor
public class BookingAutoCancelWorker {
    private static final Logger log = LoggerFactory.getLogger(BookingAutoCancelWorker.class);
    /** A booking whose cancel failed (for example a card refund that needs reconciliation) is retried after this. */
    static final Duration RETRY_AFTER = Duration.ofMinutes(15);

    private final BookingAutoCancelService service;
    private final AutoCancelRules rules;
    private final AutoCancelLeaseService leases;

    @Scheduled(fixedDelayString = "${booking.auto-cancel.scan-ms:60000}", initialDelayString = "${booking.auto-cancel.initial-delay-ms:30000}")
    public void scan() {
        if (!rules.enabled()) return;
        for (Long jobId : service.candidates()) {
            Instant now = Instant.now();
            // MySQL stores timestamps at microsecond precision; use the same value when releasing.
            Instant until = now.plus(RETRY_AFTER).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
            try {
                if (!leases.claim(jobId, now, until)) continue;
                if (service.cancelIfDue(jobId)) log.info("Booking {} auto-cancelled: not started in time", jobId);
                leases.release(jobId, until);
            } catch (RuntimeException e) {
                log.warn("Booking {} auto-cancel deferred: {} {}", jobId, e.getClass().getSimpleName(), e.getMessage());
            }
        }
    }
}
