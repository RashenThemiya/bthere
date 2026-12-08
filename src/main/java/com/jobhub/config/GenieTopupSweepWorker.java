package com.jobhub.config;

import com.jobhub.service.finance.GenieTopupService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Settles Genie wallet top-ups whose page expired without a webhook or refresh: credits a late confirmation and
 * marks abandoned pages FAILED, so no top-up stays PENDING (which would block account deletion).
 */
@Configuration
@RequiredArgsConstructor
public class GenieTopupSweepWorker {
    private static final Logger log = LoggerFactory.getLogger(GenieTopupSweepWorker.class);

    private final GenieTopupService topups;

    @Scheduled(fixedDelayString = "${wallet.topups.sweep-ms:300000}", initialDelayString = "${wallet.topups.sweep-initial-delay-ms:90000}")
    public void sweep() {
        for (Long intentId : topups.expired(50)) {
            try {
                topups.settle(intentId);
            } catch (RuntimeException e) {
                log.warn("Genie top-up {} not settled yet: {} {}", intentId, e.getClass().getSimpleName(), e.getMessage());
            }
        }
    }
}
