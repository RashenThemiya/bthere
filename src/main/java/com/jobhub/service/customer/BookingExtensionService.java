package com.jobhub.service.customer;

import com.jobhub.dto.job.CancellationApi.Cancel;
import com.jobhub.entity.job.BookingRequest;
import com.jobhub.entity.job.Job;
import com.jobhub.repository.job.BookingRequestRepository;
import com.jobhub.repository.job.JobCancellationRepository;
import com.jobhub.repository.job.JobRepository;
import com.jobhub.repository.market.MarketRepository;
import com.jobhub.repository.market.RefundPolicyRepository;
import com.jobhub.repository.provider.ServiceProviderRepository;
import com.jobhub.service.audit.AuditService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Keeps booking extensions in step with the booking they continue (run every minute by BookingExtensionWorker):
 * <ul>
 *   <li>A paid extension with the same provider starts by itself at its start time, without a start code, once that
 *       provider has actually started the earlier part; the earlier part is then finished (awaiting the customer's
 *       confirmation). If the earlier part never started, the extension is cancelled with a full refund.</li>
 *   <li>When the earlier part is cancelled (or under no-show review), its extensions are cancelled: paid ones with a
 *       full refund and no provider penalty, unpaid requests simply stopped.</li>
 *   <li>An extension with a different provider otherwise follows the normal flow (start code, auto-cancel).</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class BookingExtensionService {
    static final String PARENT_CANCELLED = "PARENT_BOOKING_CANCELLED", PARENT_NOT_STARTED = "PARENT_BOOKING_NOT_STARTED";

    private final BookingRequestRepository requests;
    private final JobRepository jobs;
    private final JobCancellationRepository cancellations;
    private final ServiceProviderRepository providers;
    private final MarketRepository markets;
    private final RefundPolicyRepository policies;
    private final BookingRequestService bookingRequests;
    private final BookingCancellationService bookingCancellations;
    private final AuditService audit;

    @Transactional(readOnly = true)
    public List<Long> candidates() {
        return requests.findExtensionIdsByStatusIn(Set.of("MATCHING", "AWAITING_CUSTOMER_CONFIRMATION", "CONFIRMED"));
    }

    /** Returns what was done: STARTED, CANCELLED, STOPPED or null for nothing. */
    @Transactional
    public String advance(Long requestId) {
        var r = requests.lockById(requestId).orElse(null);
        if (r == null || r.getExtendsJobId() == null) return null;
        // Read the earlier part without locking it: locks go extension first, earlier part second (as in START).
        var parent = requests.findByJobId(r.getExtendsJobId()).orElse(null);
        var parentJob = jobs.findById(r.getExtendsJobId()).orElse(null);
        boolean parentGone = parent == null || parentJob == null || "CANCELLED".equals(parentJob.getJobStatus())
                || Set.of("CANCELLED", "NO_SHOW_REVIEW").contains(parent.getStatus());
        if (!"CONFIRMED".equals(r.getStatus())) {
            if (!parentGone) return null;
            bookingRequests.cancelUnpaidExtension(r);
            return "STOPPED";
        }
        var job = r.getJobId() == null ? null : jobs.lockPaymentJob(r.getJobId()).orElse(null);
        if (job == null || !"CONFIRMED".equals(job.getJobStatus()) || !AutoCancelRules.paid(job)
                || cancellations.findByJobId(job.getJobId()).isPresent()) return null;
        if (parentGone) return refund(r, job, PARENT_CANCELLED, "The booking this extended was cancelled");
        var zone = ZoneId.of(markets.findById(job.getMarketId()).orElseThrow().getTimezone().trim());
        if (Instant.now().isBefore(job.getStartDatetime().atZone(zone).toInstant())) return null;
        if (!job.getAssignedServiceProviderId().equals(parentJob.getAssignedServiceProviderId())) return null;
        if (parentJob.getActualStartDatetime() == null)
            return refund(r, job, PARENT_NOT_STARTED, "The booking this extended was never started");
        bookingRequests.startExtension(r, job);
        audit.record(null, "BOOKING_EXTENSION_STARTED", "JOB", job.getJobId(), null,
                Map.of("extendsJobId", r.getExtendsJobId(), "requestId", r.getRequestId()));
        return "STARTED";
    }

    private String refund(BookingRequest r, Job job, String reason, String note) {
        Long policyId = r.getRefundPolicyId() != null ? r.getRefundPolicyId() : bookingRequests.currentRefundPolicyId(job);
        var policy = policyId == null ? null : policies.findById(policyId).orElse(null);
        var zone = ZoneId.of(markets.findById(job.getMarketId()).orElseThrow().getTimezone().trim());
        long minutesBeforeStart = Duration.between(Instant.now(), job.getStartDatetime().atZone(zone).toInstant()).toMinutes();
        var quote = RefundCalculator.autoCancelled(policy, job, minutesBeforeStart);
        Long providerUserId = job.getAssignedServiceProviderId() == null ? null
                : providers.findById(job.getAssignedServiceProviderId()).map(p -> p.getUserId()).orElse(null);
        bookingRequests.autoCancelConfirmed(r, providerUserId);
        r.setOutcomeReason(reason);
        var row = bookingCancellations.settle(r, job, quote, null, new Cancel(reason, note, null));
        audit.record(null, "BOOKING_EXTENSION_CANCELLED", "JOB", job.getJobId(), null,
                Map.of("reason", reason, "extendsJobId", r.getExtendsJobId(), "refundAmount", quote.refundAmount(),
                        "cancellationId", row.getCancellationId()));
        return "CANCELLED";
    }
}
