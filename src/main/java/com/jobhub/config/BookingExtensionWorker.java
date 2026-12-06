package com.jobhub.config;

import com.jobhub.service.customer.BookingExtensionService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;

/** Starts same-provider booking extensions on time and cancels extensions whose booking was cancelled. */
@Configuration
@RequiredArgsConstructor
public class BookingExtensionWorker {
    private static final Logger log = LoggerFactory.getLogger(BookingExtensionWorker.class);

    private final BookingExtensionService service;

    @Scheduled(fixedDelayString = "${booking.extension.scan-ms:60000}", initialDelayString = "${booking.extension.initial-delay-ms:40000}")
    public void scan() {
        for (Long requestId : service.candidates()) {
            try {
                String done = service.advance(requestId);
                if (done != null) log.info("Booking extension request {}: {}", requestId, done);
            } catch (RuntimeException e) {
                log.warn("Booking extension request {} deferred: {} {}", requestId, e.getClass().getSimpleName(), e.getMessage());
            }
        }
    }
}
