package com.jobhub.service.customer;

import com.jobhub.entity.customer.*;
import com.jobhub.repository.customer.*;
import com.jobhub.service.upload.S3PrivateDocumentService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.*;
import java.util.*;

/**
 * Scheduled document lifecycle work, each item in its own transaction so one failure never blocks the rest:
 * expiry notices (safe, enabled by default) and removal of abandoned uploads (destructive, disabled by default).
 */
@Service @RequiredArgsConstructor
public class CustomerDocumentLifecycle {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(CustomerDocumentLifecycle.class);
    private static final Set<String> VALID = Set.of("APPROVED", "PROVIDED");

    private final CustomerRequirementSubmissionRepository submissions;
    private final CustomerRequirementRepository requirements;
    private final CustomerDocumentUploadRepository uploads;
    private final CustomerDocumentNotices notices;
    private final S3PrivateDocumentService files;
    private final TransactionTemplate transactions;

    @Value("${customer.documents.expiry-warning-days:7}") int warningDays = 7;
    /** Expired answers are announced once, if they expired within this many days (older ones are not re-announced). */
    @Value("${customer.documents.expired-notice-days:30}") int expiredNoticeDays = 30;
    @Value("${customer.uploads.retention-hours:168}") long retentionHours = 168;

    /** Sends "expiring soon" and "expired" notices; each is deduplicated by its operation key, so reruns are safe. */
    public int sendExpiryNotices() {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Colombo"));
        int sent = 0;
        for (var s : submissions.findAllByExpiresOnBetweenAndStatusIn(today, today.plusDays(warningDays), VALID))
            sent += notify(s, false);
        for (var s : submissions.findAllByExpiresOnBetweenAndStatusIn(today.minusDays(expiredNoticeDays), today.minusDays(1), VALID))
            sent += notify(s, true);
        return sent;
    }

    private int notify(CustomerRequirementSubmission s, boolean expired) {
        var r = requirements.findById(s.getRequirementId()).orElse(null);
        // Only answers that still count: active requirement, current definition.
        if (r == null || !"ACTIVE".equals(r.getStatus()) || !Objects.equals(r.getDefinitionVersion(), s.getDefinitionVersion())) return 0;
        try {
            transactions.executeWithoutResult(t -> { if (expired) notices.expired(s, r); else notices.expiringSoon(s, r); });
            return 1;
        } catch (RuntimeException e) {
            log.warn("Expiry notice for submission {} deferred: {}", s.getSubmissionId(), e.getClass().getSimpleName());
            return 0;
        }
    }

    /**
     * Removes tracked uploads that were never submitted within the retention period. Untracked (older) files are
     * never selected. Each row is locked and re-checked, and a key still named by any answer is kept and marked
     * SUBMITTED. Rows are kept as DELETED for audit. Returns the number of files removed.
     */
    public int cleanupAbandonedUploads(int batch) {
        Instant before = Instant.now().minus(Duration.ofHours(retentionHours));
        int removed = 0;
        for (Long id : uploads.findAbandonedIds(before, PageRequest.of(0, batch))) {
            try {
                Boolean done = transactions.execute(t -> removeIfAbandoned(id, before));
                if (Boolean.TRUE.equals(done)) removed++;
            } catch (RuntimeException e) {
                log.warn("Upload cleanup for {} deferred: {}", id, e.getClass().getSimpleName());
            }
        }
        return removed;
    }

    private boolean removeIfAbandoned(Long id, Instant before) {
        var u = uploads.lockById(id).orElse(null);
        if (u == null || !"UPLOADED".equals(u.getStatus()) || !u.getCreatedAt().isBefore(before)) return false;
        if (submissions.existsByValueJsonContaining("\"" + u.getObjectKey() + "\"")) {
            u.setStatus("SUBMITTED"); u.setSubmittedAt(Instant.now()); uploads.save(u);
            return false;
        }
        files.deleteCustomerUpload(u.getObjectKey()); // idempotent at S3; a failure rolls back and retries later
        u.setStatus("DELETED"); u.setDeletedAt(Instant.now()); uploads.save(u);
        log.info("Removed abandoned customer upload {} (user {}, uploaded {})", u.getUploadId(), u.getUserId(), u.getCreatedAt());
        return true;
    }
}
