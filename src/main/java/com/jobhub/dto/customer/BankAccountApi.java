package com.jobhub.dto.customer;

import java.time.Instant;
import java.util.List;

/** Payout bank accounts. Responses never contain a full account number except AdminDetail. See docs/BANK_ACCOUNTS_API.md. */
public final class BankAccountApi {
    private BankAccountApi() {}

    // ---------- user ----------

    /**
     * All fields are validated by the server (400 BANK_ACCOUNT_INVALID with per-field errors). proofDocumentKey is the
     * key from POST /api/v1/uploads/documents of a passbook first page or bank statement showing the holder name and
     * account number (PDF, JPG, PNG or WebP); finance checks it before verifying.
     */
    public record Register(Long marketId, String accountHolderName, Long bankId, Long branchId, String accountNumber,
                           String proofDocumentKey) {}

    /** A rule the form should enforce; the server enforces the same rule. */
    public record FieldRule(String field, boolean required, Integer minLength, Integer maxLength, String pattern,
                            String note) {}

    public record BankOption(Long bankId, String code, String name, boolean branchRequired,
                             int accountNumberMinLength, int accountNumberMaxLength) {}

    public record BranchOption(Long branchId, String code, String name, String city) {}

    public record Form(Long marketId, String countryCode, String currencyCode, List<FieldRule> fields,
                       List<BankOption> banks) {}

    /**
     * Masked summary on a BANK_ACCOUNT payment method. verificationStatus: PENDING_VERIFICATION, VERIFIED or REJECTED.
     * rejectionReason is set only when REJECTED.
     */
    public record Summary(Long bankId, String bankCode, String bankName, Long branchId, String branchCode,
                          String branchName, String accountHolderName, String maskedAccountNumber,
                          String currencyCode, Long marketId, String verificationStatus, String rejectionReason,
                          Instant submittedAt, Instant reviewedAt, boolean proofUploaded) {}

    // ---------- admin ----------

    public record Reject(String reason) {}

    public record AdminItem(Long methodId, Long userId, String status, Summary bankAccount) {}

    /**
     * Full details for the reviewer, including the full account number. Every read is written to the audit log.
     * otherRegistrations lists other methods (any user, any status) with the same bank and account number.
     */
    public record AdminDetail(Long methodId, Long userId, String status, Summary bankAccount, String accountNumber,
                              List<Long> otherRegistrations, Proof proof) {}

    /** 10-minute link to the uploaded passbook page or statement; null for accounts added before proof was required. */
    public record Proof(String contentType, String url, Instant expiresAt) {}

    public record BankInput(String countryCode, String code, String name, String status, Boolean branchRequired,
                            Integer accountNumberMinLength, Integer accountNumberMaxLength, Integer displayOrder) {}

    public record BankView(Long bankId, String countryCode, String code, String name, String status,
                           boolean branchRequired, int accountNumberMinLength, int accountNumberMaxLength,
                           Integer displayOrder, long activeBranches) {}

    public record BranchInput(String code, String name, String city, String status) {}

    public record BranchView(Long branchId, Long bankId, String code, String name, String city, String status) {}

    public record ImportResult(int created, int updated, int unchanged) {}
}
