package com.jobhub.service.customer;

import com.jobhub.dto.job.CancellationApi.*;
import com.jobhub.entity.job.BookingRequest;
import com.jobhub.entity.job.Job;
import com.jobhub.entity.job.JobCancellation;
import com.jobhub.entity.job.ProviderPenalty;
import com.jobhub.entity.provider.ServiceProvider;
import com.jobhub.entity.market.RefundPolicy;
import com.jobhub.exception.ConflictException;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.repository.job.BookingRequestRepository;
import com.jobhub.repository.job.JobCancellationRepository;
import com.jobhub.repository.job.JobRepository;
import com.jobhub.repository.job.ProviderPenaltyRepository;
import com.jobhub.repository.market.MarketRepository;
import com.jobhub.repository.market.RefundPolicyRepository;
import com.jobhub.repository.provider.ServiceProviderRepository;
import com.jobhub.service.audit.AuditService;
import com.jobhub.service.finance.WalletService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;

/**
 * Cancelling a paid booking request before the service starts (status CONFIRMED). Refunds always go to the
 * customer's wallet. Customer cancellations follow the refund policy captured when the booking was confirmed;
 * provider cancellations refund the customer in full and charge the provider the policy's penalty; too many
 * provider cancellations within the policy's window suspend the provider. Customers of TIME_BASED bookings cannot
 * cancel once the booked start time is reached (if the provider never starts, auto-cancel refunds them in full).
 */
@Service
@RequiredArgsConstructor
public class BookingCancellationService {
    private final BookingRequestRepository requests;
    private final JobRepository jobs;
    private final ServiceProviderRepository providers;
    private final MarketRepository markets;
    private final RefundPolicyRepository policies;
    private final JobCancellationRepository cancellations;
    private final WalletService wallets;
    private final BookingRequestService bookingRequests;
    private final AuditService audit;
    private final ProviderPenaltyRepository penalties;
    private final PenaltyHold hold;

    /** TIME_BASED bookings: the customer cannot cancel once the booked start time is reached. */
    @Value("${booking.cancellation.customer-blocked-after-start:true}")
    boolean customerBlockedAfterStart = true;
    /** Penalty (% of the paid amount) when the provider cancels within the policy's grace minutes of accepting. */
    @Value("${booking.cancellation.provider-grace-penalty-percentage:4}")
    BigDecimal gracePenaltyPercentage = new BigDecimal("4");

    // ---------- customer ----------

    @Transactional(readOnly = true)
    public Quote customerPreview(Long userId, Long jobId) {
        var request = customerRequest(userId, jobId);
        var job = jobs.findById(jobId).orElseThrow(() -> new ResourceNotFoundException("Booking not found"));
        requireCancellable(request, job);
        requireNotStarted(job);
        requireNotExtension(request);
        return RefundCalculator.customer(requirePolicy(request, job), job, minutesBeforeStart(job));
    }

    @Transactional
    public Cancellation cancelByCustomer(Long userId, Long jobId, Cancel input) {
        var request = requests.lockByJobId(jobId).orElseThrow(() -> new ResourceNotFoundException("Booking not found"));
        if (!userId.equals(request.getUserId())) throw new ResourceNotFoundException("Booking not found");
        var existing = cancellations.findByJobId(jobId);
        if (existing.isPresent()) return view(existing.get(), jobs.findById(jobId).orElseThrow());
        var job = jobs.lockPaymentJob(jobId).orElseThrow(() -> new ResourceNotFoundException("Booking not found"));
        requireCancellable(request, job);
        requireNotStarted(job);
        requireNotExtension(request);
        var quote = RefundCalculator.customer(requirePolicy(request, job), job, minutesBeforeStart(job));
        requireExpected(input, quote);
        Long providerUserId = providerUserId(job);
        request.setOutcomeReason("CUSTOMER_CANCELLED");
        bookingRequests.cancelConfirmed(request, providerUserId, "BOOKING_CANCELLED_BY_CUSTOMER");
        return view(settle(request, job, quote, userId, input), job);
    }

    @Transactional(readOnly = true)
    public Cancellation customerCancellation(Long userId, Long jobId) {
        var request = customerRequest(userId, jobId);
        return found(request.getJobId());
    }

    // ---------- provider ----------

    /** What cancelling now would cost the provider; nothing is saved. */
    @Transactional(readOnly = true)
    public Quote providerPreview(Long userId, Long jobId) {
        var job = jobs.findById(jobId).orElseThrow(() -> new ResourceNotFoundException("Booking not found"));
        if (!provider(userId).getServiceProviderId().equals(job.getAssignedServiceProviderId()))
            throw new ResourceNotFoundException("Booking not found");
        var request = requests.findByJobId(jobId).orElseThrow(() -> new ResourceNotFoundException("Booking not found"));
        requireCancellable(request, job);
        return providerQuote(policy(request, job), job);
    }

    @Transactional
    public Cancellation cancelByProvider(Long userId, Long jobId, Cancel input) {
        var request = requests.lockByJobId(jobId).orElseThrow(() -> new ResourceNotFoundException("Booking not found"));
        var job = jobs.lockPaymentJob(jobId).orElseThrow(() -> new ResourceNotFoundException("Booking not found"));
        var provider = provider(userId);
        if (!provider.getServiceProviderId().equals(job.getAssignedServiceProviderId())) throw new ResourceNotFoundException("Booking not found");
        var existing = cancellations.findByJobId(jobId);
        if (existing.isPresent()) return view(existing.get(), job);
        requireCancellable(request, job);
        var policy = policy(request, job);
        var quote = providerQuote(policy, job);
        if (input.expectedPenaltyAmount() != null && input.expectedPenaltyAmount().compareTo(quote.penaltyAmount()) != 0)
            throw new ConflictException("The penalty changed to " + quote.penaltyAmount() + "; review it and try again");
        request.setOutcomeReason("PROVIDER_CANCELLED");
        bookingRequests.cancelConfirmed(request, null, null);
        var row = chargePenalty(settle(request, job, quote, userId, input), request, provider, quote, userId);
        var result = view(row, job);
        audit.record(userId, "PROVIDER_CANCELLED_PAID_BOOKING", "JOB", jobId, null, result);
        return result;
    }

    @Transactional(readOnly = true)
    public Cancellation providerCancellation(Long userId, Long jobId) {
        var job = jobs.findById(jobId).orElseThrow(() -> new ResourceNotFoundException("Booking not found"));
        if (!providerId(userId).equals(job.getAssignedServiceProviderId())) throw new ResourceNotFoundException("Booking not found");
        return found(jobId);
    }

    // ---------- admin ----------

    @Transactional(readOnly = true)
    public Cancellation adminCancellation(Long jobId) {
        return found(jobId);
    }

    // ---------- internals ----------

    /**
     * Records the quote's penalty (if any) against the cancellation, collects what the provider's wallet allows,
     * suspends the provider at the policy's cancellation limit and applies the penalty payment hold. Used by provider
     * cancellations and by auto-cancel of a provider who never showed up.
     */
    JobCancellation chargePenalty(JobCancellation row, BookingRequest request, ServiceProvider provider, Quote quote, Long actorUserId) {
        Long providerUserId = provider.getUserId();
        row.setPenaltyAmount(quote.penaltyAmount());
        if (quote.penaltyAmount().signum() > 0) {
            var penalty = new ProviderPenalty();
            penalty.setJobId(row.getJobId()); penalty.setCancellationId(row.getCancellationId());
            penalty.setServiceProviderId(provider.getServiceProviderId()); penalty.setProviderUserId(providerUserId);
            penalty.setCustomerUserId(request.getUserId()); penalty.setCurrencyCode(quote.currencyCode());
            penalty.setPenaltyAmount(quote.penaltyAmount()); penalty.setCustomerShareAmount(quote.penaltyCustomerAmount());
            penalty.setCollectedAmount(BigDecimal.ZERO.setScale(2)); penalty.setCustomerPaidAmount(BigDecimal.ZERO.setScale(2));
            penalty.setPenaltyPercentage(quote.penaltyPercentage()); penalty.setPenaltyFee(quote.penaltyFee());
            penalty.setTierName(quote.penaltyTierName()); penalty.setRefundPolicyId(quote.refundPolicyId());
            penalty.setRefundPolicyVersion(quote.refundPolicyVersion()); penalty.setStatus("OUTSTANDING");
            penalty = penalties.saveAndFlush(penalty);
            row.setPenaltyId(penalty.getPenaltyId());
            wallets.collectProviderPenalty(penalty.getPenaltyId(), actorUserId);
        }
        row = cancellations.saveAndFlush(row);
        var policy = quote.refundPolicyId() == null ? null : policies.findById(quote.refundPolicyId()).orElse(null);
        if (suspendIfOverLimit(provider, policy, providerUserId)) {
            row.setProviderSuspended(true);
            row = cancellations.saveAndFlush(row);
        }
        hold.update(providerUserId);
        return row;
    }

    private Quote providerQuote(RefundPolicy policy, Job job) {
        long sinceAccepted = job.getCreatedAt() == null ? Long.MAX_VALUE
                : Duration.between(job.getCreatedAt(), LocalDateTime.now()).toMinutes();
        return RefundCalculator.provider(policy, job, minutesBeforeStart(job), sinceAccepted, gracePenaltyPercentage);
    }

    /**
     * Counts the provider's cancellations (waived ones excluded) within the policy's window, this one included, and
     * suspends the provider at the limit. A suspended provider gets no new offers and cannot accept any.
     */
    boolean suspendIfOverLimit(ServiceProvider provider, RefundPolicy policy, Long userId) {
        if (policy == null || policy.getProviderCancellationLimit() == null || policy.getProviderCancellationWindowDays() == null)
            return false;
        long count = cancellations.countProviderCancellationsSince(userId,
                LocalDateTime.now().minusDays(policy.getProviderCancellationWindowDays()));
        String before = provider.getStatus();
        if (count < policy.getProviderCancellationLimit() || !PenaltyHold.worksExistingBookings(before)) return false;
        provider.setStatus("SUSPENDED");
        providers.save(provider);
        audit.record(null, "PROVIDER_SUSPENDED_FOR_CANCELLATIONS", "SERVICE_PROVIDER", provider.getServiceProviderId(),
                Map.of("status", before), Map.of("status", "SUSPENDED", "cancellations", count,
                        "limit", policy.getProviderCancellationLimit(), "windowDays", policy.getProviderCancellationWindowDays()));
        return true;
    }

    JobCancellation settle(BookingRequest request, Job job, Quote quote, Long actorUserId, Cancel input) {
        var operation = wallets.refundCancelledRequestBooking(request.getUserId(), job.getJobId(), quote.refundAmount(),
                quote.providerAmount(), quote.platformAmount(), actorUserId);
        var row = new JobCancellation();
        row.setJobId(job.getJobId()); row.setRequestId(request.getRequestId());
        row.setCancelledByUserId(actorUserId); row.setCancelledBy(quote.cancelledBy());
        row.setReason(input.reason().trim()); row.setNote(input.note() == null || input.note().isBlank() ? null : input.note().trim());
        row.setCurrencyCode(quote.currencyCode()); row.setPaidAmount(quote.paidAmount());
        row.setRefundAmount(quote.refundAmount()); row.setRefundPercentage(quote.refundPercentage());
        row.setCancellationFee(quote.cancellationFee()); row.setProviderAmount(quote.providerAmount());
        row.setPlatformAmount(quote.platformAmount()); row.setRefundDestination(quote.refundDestination());
        row.setMinutesBeforeStart(quote.minutesBeforeStart()); row.setRefundPolicyId(quote.refundPolicyId());
        row.setRefundPolicyVersion(quote.refundPolicyVersion()); row.setRefundTierName(quote.refundTierName());
        row.setWalletOperationId(operation.operationId());
        row = cancellations.saveAndFlush(row);
        audit.record(actorUserId, "BOOKING_CANCELLED", "JOB", job.getJobId(), null,
                Map.of("cancelledBy", quote.cancelledBy(), "refundAmount", quote.refundAmount()));
        return row;
    }

    private void requireCancellable(BookingRequest request, Job job) {
        if (!"CONFIRMED".equals(request.getStatus()) || !"CONFIRMED".equals(job.getJobStatus()))
            throw new ConflictException("Only a paid booking that has not started can be cancelled");
        boolean paid = "CARD".equals(job.getPaymentMethod()) && "PAID".equals(job.getPaymentStatus())
                || "WALLET".equals(job.getPaymentMethod()) && "RESERVED".equals(job.getPaymentStatus());
        if (!paid) throw new ConflictException("Only a paid booking that has not started can be cancelled");
    }

    /** A paid extension cannot be cancelled by the customer (it is refunded in full if its booking is cancelled). */
    private void requireNotExtension(BookingRequest request) {
        if (request.getExtendsJobId() != null)
            throw new ConflictException("A paid extension cannot be cancelled", "EXTENSION_NOT_CANCELLABLE");
    }

    /** TIME_BASED bookings cannot be cancelled by the customer once the booked start time is reached. */
    private void requireNotStarted(Job job) {
        if (!customerBlockedAfterStart || job.getSchedulingModel() != null && !"TIME_BASED".equals(job.getSchedulingModel())) return;
        Duration untilStart = timeUntilStart(job);
        if (untilStart.isNegative() || untilStart.isZero())
            throw new ConflictException("This booking has reached its start time and can no longer be cancelled. If the provider"
                    + " does not start the service, it is cancelled automatically with a full refund.", "CANCELLATION_CLOSED_AFTER_START");
    }

    private void requireExpected(Cancel input, Quote quote) {
        if (input.expectedRefundAmount() != null && input.expectedRefundAmount().compareTo(quote.refundAmount()) != 0)
            throw new ConflictException("The refund amount changed to " + quote.refundAmount() + "; review it and try again");
    }

    private RefundPolicy requirePolicy(BookingRequest request, Job job) {
        var policy = policy(request, job);
        if (policy == null) throw new ConflictException("No refund policy is configured for this service; contact support to cancel");
        return policy;
    }

    /** The policy captured at confirmation; bookings confirmed before snapshots existed use today's policy. */
    private RefundPolicy policy(BookingRequest request, Job job) {
        Long id = request.getRefundPolicyId() != null ? request.getRefundPolicyId() : bookingRequests.currentRefundPolicyId(job);
        return id == null ? null : policies.findById(id).orElse(null);
    }

    private long minutesBeforeStart(Job job) {
        return timeUntilStart(job).toMinutes();
    }

    private Duration timeUntilStart(Job job) {
        var zone = ZoneId.of(markets.findById(job.getMarketId()).orElseThrow().getTimezone());
        return Duration.between(Instant.now(), job.getStartDatetime().atZone(zone).toInstant());
    }

    private BookingRequest customerRequest(Long userId, Long jobId) {
        var request = requests.findByJobId(jobId).orElseThrow(() -> new ResourceNotFoundException("Booking not found"));
        if (!userId.equals(request.getUserId())) throw new ResourceNotFoundException("Booking not found");
        return request;
    }

    private Long providerUserId(Job job) {
        return job.getAssignedServiceProviderId() == null ? null
                : providers.findById(job.getAssignedServiceProviderId()).map(p -> p.getUserId()).orElse(null);
    }

    private Long providerId(Long userId) {
        return provider(userId).getServiceProviderId();
    }

    private ServiceProvider provider(Long userId) {
        return providers.findByUserId(userId).orElseThrow(() -> new ResourceNotFoundException("Provider not found"));
    }

    private Cancellation found(Long jobId) {
        var row = cancellations.findByJobId(jobId).orElseThrow(() -> new ResourceNotFoundException("Cancellation not found"));
        return view(row, jobs.findById(jobId).orElse(null));
    }

    private Cancellation view(JobCancellation c, Job job) {
        var penalty = c.getPenaltyId() == null || penalties == null ? null
                : penalties.findById(c.getPenaltyId()).map(BookingCancellationService::penaltyView).orElse(null);
        return new Cancellation(c.getCancellationId(), c.getJobId(), c.getRequestId(), c.getCancelledBy(),
                c.getCancelledByUserId(), c.getReason(), c.getNote(), c.getCurrencyCode(), c.getPaidAmount(),
                c.getRefundAmount(), c.getRefundPercentage(), c.getCancellationFee(), c.getProviderAmount(),
                c.getPlatformAmount(), c.getRefundDestination(), c.getMinutesBeforeStart(), c.getRefundPolicyId(),
                c.getRefundPolicyVersion(), c.getRefundTierName(), c.getWalletOperationId(),
                job == null ? null : job.getPaymentStatus(), c.getCreatedAt(), penalty, c.isProviderSuspended());
    }

    public static Penalty penaltyView(ProviderPenalty p) {
        return new Penalty(p.getPenaltyId(), p.getJobId(), p.getServiceProviderId(), p.getCurrencyCode(), p.getPenaltyAmount(),
                p.getPenaltyPercentage(), p.getPenaltyFee(), p.getTierName(), p.getCustomerShareAmount(),
                p.getCustomerPaidAmount(), p.getCollectedAmount(), p.outstanding(), p.getStatus(), p.getRefundPolicyId(),
                p.getRefundPolicyVersion(), p.getWaiveReason(), p.getWaivedAt(), p.getCreatedAt());
    }
}
