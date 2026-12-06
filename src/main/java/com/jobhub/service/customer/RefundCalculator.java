package com.jobhub.service.customer;

import com.jobhub.dto.job.CancellationApi.Quote;
import com.jobhub.entity.job.Job;
import com.jobhub.entity.market.RefundPolicy;
import com.jobhub.entity.market.RefundPolicyTier;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;

/** Pure refund arithmetic for cancelled paid bookings. Amounts are LKR with 2 decimals; rounding favours no one twice. */
public final class RefundCalculator {
    public static final String CUSTOMER = "CUSTOMER", PROVIDER = "PROVIDER", WALLET = "WALLET";
    public static final String PROVIDER_NO_SHOW_TIER = "Provider did not show up";
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private RefundCalculator() {}

    /**
     * Customer cancellation: the tier with the largest minimumMinutesBeforeStart that is still reached gives the
     * refund percentage and fee. The platform fee is excluded from the refundable base unless the policy refunds it,
     * and then the platform keeps all of it; only the rest of the kept amount is split between provider and platform.
     */
    public static Quote customer(RefundPolicy policy, Job job, long minutesBeforeStart) {
        BigDecimal paid = money(job.getExpectedAmount());
        BigDecimal platformFee = job.getPlatformFee() == null ? BigDecimal.ZERO : money(job.getPlatformFee()).min(paid);
        RefundPolicyTier tier = tier(policy, minutesBeforeStart);
        BigDecimal percentage = tier == null ? BigDecimal.ZERO : tier.getRefundPercentage();
        BigDecimal fee = tier == null || tier.getCancellationFee() == null ? BigDecimal.ZERO : money(tier.getCancellationFee());
        BigDecimal base = policy.isPlatformFeeRefundable() ? paid : paid.subtract(platformFee);
        BigDecimal refund = percent(base, percentage).subtract(fee).max(BigDecimal.ZERO).min(paid);
        BigDecimal retained = paid.subtract(refund);
        BigDecimal provider = providerShare(job, paid, retained, policy.isPlatformFeeRefundable() ? BigDecimal.ZERO : platformFee,
                policy.getRetainedProviderSharePercentage());
        return new Quote(job.getJobId(), CUSTOMER, job.getCurrencyCode(), paid, refund, percentage, fee, retained,
                provider, retained.subtract(provider), policy.isPlatformFeeRefundable(), WALLET, minutesBeforeStart,
                policy.getPolicyId(), policy.getVersion(), tier == null ? null : tier.getName());
    }

    /**
     * Approved customer no-show: refundPercentage of the refundable base goes back to the customer (platform fee
     * excluded unless the policy refunds it, and then kept whole by the platform); providerSharePercentage of the rest of
     * the kept amount goes to the provider, or the booking's normal provider/platform ratio when null. policy may be
     * null when the admin supplied the percentage.
     */
    public static Quote customerNoShow(RefundPolicy policy, Job job, BigDecimal refundPercentage,
                                       BigDecimal providerSharePercentage, long minutesBeforeStart) {
        BigDecimal paid = money(job.getExpectedAmount());
        BigDecimal platformFee = job.getPlatformFee() == null ? BigDecimal.ZERO : money(job.getPlatformFee()).min(paid);
        boolean feeRefundable = policy != null && policy.isPlatformFeeRefundable();
        BigDecimal base = feeRefundable ? paid : paid.subtract(platformFee);
        BigDecimal refund = percent(base, refundPercentage).max(BigDecimal.ZERO).min(paid);
        BigDecimal retained = paid.subtract(refund);
        BigDecimal provider = providerShare(job, paid, retained, feeRefundable ? BigDecimal.ZERO : platformFee,
                providerSharePercentage);
        return new Quote(job.getJobId(), "CUSTOMER_NO_SHOW", job.getCurrencyCode(), paid, refund, refundPercentage,
                BigDecimal.ZERO.setScale(2), retained, provider, retained.subtract(provider), feeRefundable, WALLET,
                minutesBeforeStart, policy == null ? null : policy.getPolicyId(), policy == null ? null : policy.getVersion(), null);
    }

    /** Rejected no-show complaint: the customer gets everything back; provider and platform keep nothing. */
    public static Quote noShowRejected(RefundPolicy policy, Job job, long minutesBeforeStart) {
        BigDecimal paid = money(job.getExpectedAmount());
        BigDecimal zero = BigDecimal.ZERO.setScale(2);
        return new Quote(job.getJobId(), "NO_SHOW_REJECTED", job.getCurrencyCode(), paid, paid, HUNDRED.setScale(2),
                zero, zero, zero, zero, true, WALLET, minutesBeforeStart,
                policy == null ? null : policy.getPolicyId(), policy == null ? null : policy.getVersion(), null);
    }

    /**
     * Auto-cancel because the provider never started: the customer gets everything back (no cancellation fee,
     * platform fee included); provider and platform keep nothing. cancelledBy is SYSTEM.
     */
    public static Quote autoCancelled(RefundPolicy policy, Job job, long minutesBeforeStart) {
        return autoCancelled(policy, job, minutesBeforeStart, null);
    }

    /**
     * Auto-cancel with a provider no-show penalty: as {@link #autoCancelled(RefundPolicy, Job, long)}, and the provider
     * owes noShowPenaltyPercentage of the paid amount (null or zero: no penalty). penaltyCustomerSharePercentage of
     * the penalty goes to the customer.
     */
    public static Quote autoCancelled(RefundPolicy policy, Job job, long minutesBeforeStart, BigDecimal noShowPenaltyPercentage) {
        BigDecimal paid = money(job.getExpectedAmount());
        BigDecimal zero = BigDecimal.ZERO.setScale(2);
        boolean charged = noShowPenaltyPercentage != null && noShowPenaltyPercentage.signum() > 0;
        BigDecimal penalty = charged ? percent(paid, noShowPenaltyPercentage).min(paid) : zero;
        return new Quote(job.getJobId(), AutoCancelRules.SYSTEM, job.getCurrencyCode(), paid, paid, HUNDRED.setScale(2),
                zero, zero, zero, zero, true, WALLET, minutesBeforeStart,
                policy == null ? null : policy.getPolicyId(), policy == null ? null : policy.getVersion(), null,
                penalty, charged ? noShowPenaltyPercentage : null, charged ? zero : null, customerShare(policy, penalty),
                charged ? PROVIDER_NO_SHOW_TIER : null, false);
    }

    /** Provider cancellation always refunds the customer in full; the provider and platform keep nothing. */
    public static Quote provider(RefundPolicy policy, Job job, long minutesBeforeStart) {
        return provider(policy, job, minutesBeforeStart, Long.MAX_VALUE);
    }

    public static Quote provider(RefundPolicy policy, Job job, long minutesBeforeStart, long minutesSinceAccepted) {
        return provider(policy, job, minutesBeforeStart, minutesSinceAccepted, null);
    }

    /**
     * Provider cancellation: the customer is refunded in full, and the provider owes a penalty from the tier
     * reached (paid x providerPenaltyPercentage + providerPenaltyFee, at most the paid amount). Within the policy's
     * grace minutes after accepting the penalty is gracePenaltyPercentage of the paid amount instead (null or zero:
     * none). penaltyCustomerSharePercentage of the penalty goes to the customer.
     */
    public static Quote provider(RefundPolicy policy, Job job, long minutesBeforeStart, long minutesSinceAccepted,
                                 BigDecimal gracePenaltyPercentage) {
        BigDecimal paid = money(job.getExpectedAmount());
        BigDecimal zero = BigDecimal.ZERO.setScale(2);
        BigDecimal penalty = zero, percentage = null, fee = null, customerShare = zero;
        String tierName = null;
        boolean grace = false;
        if (policy != null) {
            Integer graceMinutes = policy.getProviderPenaltyGraceMinutes();
            grace = graceMinutes != null && graceMinutes > 0 && minutesSinceAccepted < graceMinutes;
            RefundPolicyTier tier = grace ? null : tier(policy, minutesBeforeStart);
            if (tier != null) {
                tierName = tier.getName();
                percentage = tier.getProviderPenaltyPercentage() == null ? zero : tier.getProviderPenaltyPercentage();
                fee = tier.getProviderPenaltyFee() == null ? zero : money(tier.getProviderPenaltyFee());
                penalty = percent(paid, percentage).add(fee).min(paid);
            } else if (grace && gracePenaltyPercentage != null && gracePenaltyPercentage.signum() > 0) {
                tierName = "Within " + graceMinutes + " minutes of accepting";
                percentage = gracePenaltyPercentage;
                fee = zero;
                penalty = percent(paid, percentage).min(paid);
            }
            customerShare = customerShare(policy, penalty);
        }
        return new Quote(job.getJobId(), PROVIDER, job.getCurrencyCode(), paid, paid, HUNDRED.setScale(2),
                zero, zero, zero, zero, true, WALLET, minutesBeforeStart,
                policy == null ? null : policy.getPolicyId(), policy == null ? null : policy.getVersion(), null,
                penalty, percentage, fee, customerShare, tierName, grace);
    }

    private static BigDecimal customerShare(RefundPolicy policy, BigDecimal penalty) {
        if (policy == null || policy.getPenaltyCustomerSharePercentage() == null) return BigDecimal.ZERO.setScale(2);
        return percent(penalty, policy.getPenaltyCustomerSharePercentage()).min(penalty);
    }

    private static RefundPolicyTier tier(RefundPolicy policy, long minutesBeforeStart) {
        return policy.getTiers().stream()
                .filter(t -> t.getMinimumMinutesBeforeStart() <= Math.max(0, minutesBeforeStart))
                .max(Comparator.comparing(RefundPolicyTier::getMinimumMinutesBeforeStart))
                .orElse(null);
    }

    /**
     * Provider's part of the kept amount. A platform fee that is not refunded stays with the platform; the rest is
     * split by sharePercentage, or when null by the booking's own split of the amount excluding that fee.
     */
    private static BigDecimal providerShare(Job job, BigDecimal paid, BigDecimal retained, BigDecimal keptFee,
                                            BigDecimal sharePercentage) {
        BigDecimal shared = retained.subtract(keptFee).max(BigDecimal.ZERO);
        BigDecimal provider = sharePercentage != null ? percent(shared, sharePercentage)
                : providerRatio(job, paid.subtract(keptFee), shared);
        return provider.min(shared);
    }

    private static BigDecimal providerRatio(Job job, BigDecimal paid, BigDecimal retained) {
        if (paid.signum() == 0 || job.getProviderEarnings() == null) return BigDecimal.ZERO.setScale(2);
        return retained.multiply(job.getProviderEarnings()).divide(paid, 2, RoundingMode.DOWN);
    }

    private static BigDecimal percent(BigDecimal amount, BigDecimal percentage) {
        return amount.multiply(percentage).divide(HUNDRED, 2, RoundingMode.DOWN);
    }

    private static BigDecimal money(BigDecimal value) {
        return value.setScale(2, RoundingMode.UNNECESSARY);
    }
}
