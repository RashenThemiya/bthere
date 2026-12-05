package com.jobhub.config;

import com.jobhub.repository.account.AccountDeletionRequestRepository;
import com.jobhub.service.account.AccountDeletionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/** Completes account deletions whose waiting period has passed. Each request runs in its own transaction. */
@Slf4j
@Component
@RequiredArgsConstructor
public class AccountDeletionWorker {
    private final AccountDeletionRequestRepository requests;
    private final AccountDeletionService deletions;

    @Scheduled(fixedDelayString = "${account.deletion.scan-ms:3600000}", initialDelayString = "${account.deletion.initial-delay-ms:120000}")
    public void run() {
        for (var due : requests.findDueRequests(LocalDateTime.now(), PageRequest.of(0, 100))) {
            try {
                deletions.processDue(due.getRequestId(), due.getUserId());
            } catch (RuntimeException e) {
                log.warn("Account deletion request {} could not be processed: {}", due.getRequestId(), e.getClass().getSimpleName());
            }
        }
    }
}
