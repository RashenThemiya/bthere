package com.jobhub.service.customer;

import com.jobhub.repository.job.ProviderPenaltyRepository;
import com.jobhub.repository.provider.ServiceProviderRepository;
import com.jobhub.service.audit.AuditService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Penalty payment hold: a provider who owes more than booking.penalty.hold-limit (LKR) in unpaid penalties gets no
 * new offers and cannot accept any until the debt is paid in full; bookings they already have continue normally.
 * Implemented as provider status PAYMENT_HOLD so discovery, which only offers ACTIVE providers, skips them.
 * SUSPENDED wins over the hold and is never changed here.
 */
@Component
@RequiredArgsConstructor
public class PenaltyHold {
    public static final String STATUS = "PAYMENT_HOLD";
    static final String CURRENCY = "LKR";

    private final ServiceProviderRepository providers;
    private final ProviderPenaltyRepository penalties;
    private final AuditService audit;

    @Value("${booking.penalty.hold-limit:1000}")
    BigDecimal limit = new BigDecimal("1000");

    /** True for provider statuses that may not receive or accept new bookings. */
    public static boolean blocksNewBookings(String providerStatus) {
        return "SUSPENDED".equals(providerStatus) || STATUS.equals(providerStatus);
    }

    /** True for statuses whose existing bookings carry on as normal (contact details shown and so on). */
    public static boolean worksExistingBookings(String providerStatus) {
        return "ACTIVE".equals(providerStatus) || STATUS.equals(providerStatus);
    }

    public BigDecimal limit() { return limit; }

    public BigDecimal owed(Long providerUserId) {
        BigDecimal total = penalties.outstandingTotal(providerUserId, CURRENCY);
        return total == null ? BigDecimal.ZERO : total;
    }

    /**
     * Call after anything that changes what the provider owes. An ACTIVE provider owing more than the limit goes on
     * hold; a provider on hold who owes nothing becomes ACTIVE. Returns the provider's status afterwards (null when
     * the user is not a provider).
     */
    public String update(Long providerUserId) {
        if (providerUserId == null) return null;
        var provider = providers.findByUserId(providerUserId).orElse(null);
        if (provider == null) return null;
        String before = provider.getStatus();
        BigDecimal owed = owed(providerUserId);
        String after = before;
        if ("ACTIVE".equals(before) && owed.compareTo(limit) > 0) after = STATUS;
        else if (STATUS.equals(before) && owed.signum() <= 0) after = "ACTIVE";
        if (java.util.Objects.equals(after, before)) return before;
        provider.setStatus(after);
        providers.save(provider);
        audit.record(null, STATUS.equals(after) ? "PROVIDER_PENALTY_HOLD" : "PROVIDER_PENALTY_HOLD_RELEASED",
                "SERVICE_PROVIDER", provider.getServiceProviderId(), Map.of("status", before),
                Map.of("status", after, "owed", owed, "limit", limit));
        return after;
    }
}
