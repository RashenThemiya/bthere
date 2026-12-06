package com.jobhub.service.customer;

import com.jobhub.dto.job.BookingRequestsApi.ExtraPayChoice;
import com.jobhub.dto.job.BookingRequestsApi.ExtraPayOptions;
import com.jobhub.dto.job.BookingRequestsApi.ExtraPaySettings;
import com.jobhub.dto.job.BookingRequestsApi.ExtraPaySettingsUpdate;
import com.jobhub.entity.job.BookingRequestPolicy;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.repository.job.BookingRequestPolicyRepository;
import com.jobhub.service.audit.AuditService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * "Add extra": after a search finds no provider, the customer may retry with an extra amount on top of the booking
 * price to attract providers. The extra goes entirely to the provider (no platform fee). Suggested extras are
 * percentages of the booking price (per service option, admin-editable); the customer may instead enter a custom
 * amount up to the option's maximum percentage. The extra can be raised on later retries but never lowered.
 */
@Service
@RequiredArgsConstructor
public class ExtraPayService {
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private final BookingRequestPolicyRepository policies;
    private final AuditService audit;

    @Transactional(readOnly = true)
    public ExtraPaySettings settings(Long optionId) {
        return view(policy(optionId));
    }

    @Transactional
    public ExtraPaySettings update(Long adminId, Long optionId, ExtraPaySettingsUpdate in) {
        var p = policy(optionId);
        var before = view(p);
        var sorted = in.percentages().stream().map(v -> v.setScale(2, RoundingMode.UNNECESSARY)).distinct().sorted().toList();
        if (sorted.size() != in.percentages().size()) throw new IllegalArgumentException("Percentages must be different from each other");
        BigDecimal max = in.maxPercentage().setScale(2, RoundingMode.UNNECESSARY);
        if (sorted.get(sorted.size() - 1).compareTo(max) > 0)
            throw new IllegalArgumentException("Suggested percentages cannot be above maxPercentage");
        p.setExtraPayEnabled(in.enabled());
        p.setExtraPayPercentages(String.join(",", sorted.stream().map(BigDecimal::toPlainString).toList()));
        p.setExtraPayCustomAllowed(in.customAllowed());
        p.setExtraPayMaxPercentage(max);
        policies.save(p);
        var after = view(p);
        audit.record(adminId, "EXTRA_PAY_SETTINGS_UPDATED", "SERVICE_OPTION", optionId, before, after);
        return after;
    }

    /** The screen for an unmatched request. base is the booking price without any extra. */
    static ExtraPayOptions options(Long requestId, BookingRequestPolicy p, String currency, BigDecimal base, BigDecimal current) {
        BigDecimal now = current == null ? BigDecimal.ZERO.setScale(2) : current;
        if (p == null || !p.isExtraPayEnabled() || base == null || base.signum() <= 0)
            return new ExtraPayOptions(requestId, false, currency, base, now, List.of(), false, null, null);
        BigDecimal max = maximum(p, base);
        var choices = new ArrayList<ExtraPayChoice>();
        for (BigDecimal percentage : percentages(p)) {
            BigDecimal extra = base.multiply(percentage).divide(HUNDRED, 0, RoundingMode.HALF_UP).setScale(2);
            if (extra.compareTo(now) > 0 && extra.compareTo(max) <= 0)
                choices.add(new ExtraPayChoice(percentage, extra, base.add(extra)));
        }
        return new ExtraPayOptions(requestId, true, currency, base, now, choices, p.isExtraPayCustomAllowed(), now, max);
    }

    /**
     * The extra for a retry. requested null keeps the previous extra. Otherwise it must be a suggested amount or, if
     * custom amounts are allowed, any amount from the previous extra up to the maximum.
     */
    static BigDecimal extraFor(BookingRequestPolicy p, BigDecimal base, BigDecimal previous, BigDecimal requested) {
        BigDecimal before = previous == null ? BigDecimal.ZERO.setScale(2) : previous;
        if (requested == null || requested.compareTo(before) == 0) return before.signum() == 0 ? null : before;
        if (p == null || !p.isExtraPayEnabled()) throw new IllegalArgumentException("Adding extra is not available for this service");
        BigDecimal extra = requested.setScale(2, RoundingMode.UNNECESSARY);
        if (extra.compareTo(before) < 0)
            throw new IllegalArgumentException("The extra cannot be lower than the LKR " + before.toPlainString() + " already offered");
        if (extra.compareTo(maximum(p, base)) > 0)
            throw new IllegalArgumentException("The extra can be at most LKR " + maximum(p, base).toPlainString());
        if (!p.isExtraPayCustomAllowed() && options(null, p, null, base, before).choices().stream()
                .noneMatch(c -> c.extraAmount().compareTo(extra) == 0))
            throw new IllegalArgumentException("Choose one of the suggested extra amounts");
        return extra.signum() == 0 ? null : extra;
    }

    static BigDecimal maximum(BookingRequestPolicy p, BigDecimal base) {
        return base.multiply(p.getExtraPayMaxPercentage()).divide(HUNDRED, 2, RoundingMode.DOWN);
    }

    static List<BigDecimal> percentages(BookingRequestPolicy p) {
        String raw = p.getExtraPayPercentages();
        if (raw == null || raw.isBlank()) return List.of();
        return Arrays.stream(raw.split(",")).map(String::trim).filter(v -> !v.isEmpty())
                .map(v -> new BigDecimal(v).setScale(2, RoundingMode.HALF_UP)).sorted().toList();
    }

    private BookingRequestPolicy policy(Long optionId) {
        return policies.findById(optionId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking request policy not found for this option"));
    }

    private static ExtraPaySettings view(BookingRequestPolicy p) {
        return new ExtraPaySettings(p.getOptionId(), p.isExtraPayEnabled(), percentages(p), p.isExtraPayCustomAllowed(),
                p.getExtraPayMaxPercentage());
    }
}
