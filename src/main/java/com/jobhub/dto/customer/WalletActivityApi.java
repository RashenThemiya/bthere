package com.jobhub.dto.customer;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** GET /api/v1/me/wallets/{currency}/activity. See docs/WALLET_ACTIVITY_API.md. */
public final class WalletActivityApi {
    private WalletActivityApi() {}

    /**
     * wallet is null when the user has no wallet in this currency yet (items is then empty). pendingCount counts all
     * PENDING top-ups/withdrawals of this wallet regardless of the filters. nextCursor is null on the last page.
     */
    public record Page(List<Item> items, String nextCursor, WalletApi.Balance wallet, long pendingCount,
                       Instant serverTime) {}

    /**
     * One user-visible money event. activityId is stable ("intent:71", "operation:902"). amount is always positive;
     * direction says how it moved for this wallet (CREDIT, DEBIT or NONE for a move between your own buckets).
     */
    public record Item(String activityId, String type, String status, String sourceStatus, String direction,
                       BigDecimal amount, String currencyCode, Instant createdAt, Instant updatedAt,
                       Long intentId, Long operationId, List<Long> ledgerOperationIds, Long jobId,
                       List<BucketChange> walletChanges, PaymentMethod paymentMethod, Booking booking,
                       Earnings earnings, List<String> actions, String statusPath) {}

    /** Net change of one wallet bucket (AVAILABLE, RESERVED or PENDING) caused by this activity. */
    public record BucketChange(String bucket, BigDecimal delta) {}

    /** Masked; null fields when the method was deleted (methodId is kept). */
    public record PaymentMethod(Long methodId, String type, String displayLabel, String brand, String bankName,
                                String maskedAccountNumber) {}

    public record Booking(Long jobId, String serviceName, String optionName) {}

    /**
     * EARNING items only. netEarnings is what this wallet received. grossAmount/platformFee/bookingNetEarnings are the
     * whole booking's figures (they differ from netEarnings for team bookings and cancellation shares).
     */
    public record Earnings(BigDecimal grossAmount, BigDecimal platformFee, BigDecimal bookingNetEarnings,
                           BigDecimal netEarnings) {}
}
