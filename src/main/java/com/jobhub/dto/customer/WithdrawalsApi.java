package com.jobhub.dto.customer;

import java.math.BigDecimal;
import java.time.Instant;

/** Withdrawals paid by bank transfer. See docs/WITHDRAWALS_API.md. */
public final class WithdrawalsApi {
    private WithdrawalsApi() {}

    public static final String PROCESSING = "PROCESSING", PAID = "PAID", REJECTED = "REJECTED";
    /** Admin-only states while the withdrawal is in a Paymaster bank file; the owner still sees PROCESSING. */
    public static final String PAYMASTER_GENERATED = "PAYMASTER_GENERATED", PAYMENT_PROCESSING = "PAYMENT_PROCESSING";

    /**
     * A withdrawal as its owner sees it. status: PROCESSING (amount held in the wallet), PAID (sent; bankReference
     * set) or REJECTED (amount back in the wallet; rejectionReason set). bankAccount never has the full number.
     */
    public record View(Long withdrawalId, String status, BigDecimal amount, String currencyCode, Long methodId,
                       String bankAccountLabel, BankAccountApi.Summary bankAccount, String bankReference,
                       String rejectionReason, Instant requestedAt, Instant processedAt) {}

    /**
     * Finance admin list row. testMoney: the wallet money came from the mock or a sandbox gateway; mark it paid or
     * rejected without sending a real transfer. status also PAYMASTER_GENERATED or PAYMENT_PROCESSING while the
     * withdrawal is in Paymaster file paymasterFileId.
     */
    public record AdminItem(Long withdrawalId, Long userId, String accountType, String name, String phoneNumber,
                            String email, String status, BigDecimal amount, String currencyCode, String fundingMode,
                            boolean testMoney, Long methodId, String bankAccountLabel, BankAccountApi.Summary bankAccount,
                            String bankReference, String rejectionReason, Long processedByUserId, Instant requestedAt,
                            Instant processedAt, Long paymasterFileId) {}

    /** One withdrawal with the full account number to transfer to (every read is audited) and the wallet balance. */
    public record AdminDetail(AdminItem withdrawal, String accountNumber, BigDecimal walletAvailable,
                              BigDecimal walletReserved, String walletStatus) {}

    public record MarkPaid(String bankReference) {}

    public record Reject(String reason) {}
}
