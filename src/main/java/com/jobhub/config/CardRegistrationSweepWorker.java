package com.jobhub.config;

import com.jobhub.service.finance.CardRegistrationService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;

/** Settles add-card pages that expired without a webhook: a late card still counts, an abandoned page becomes EXPIRED. */
@Configuration
@RequiredArgsConstructor
public class CardRegistrationSweepWorker {
    private static final Logger log = LoggerFactory.getLogger(CardRegistrationSweepWorker.class);
    private final CardRegistrationService registrations;

    @Scheduled(fixedDelayString = "${cards.registrations.sweep-ms:60000}", initialDelayString = "${cards.registrations.sweep-initial-delay-ms:120000}")
    public void sweep() {
        for (Long id : registrations.expired(50)) {
            try { registrations.settle(id); }
            catch (RuntimeException e) { log.warn("Card registration {} not settled yet: {} {}", id, e.getClass().getSimpleName(), e.getMessage()); }
        }
    }
}
