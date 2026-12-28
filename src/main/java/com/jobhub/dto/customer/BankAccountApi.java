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
    /**
     * Either bankId (from the form's banks) or, when the bank is not listed, bankName typed by the user with optional
     * branchName and swiftCode. Never both.
     */
    public record Register(Long marketId, String accountHolderName, Long bankId, Long branchId, String accountNumber,
                           String proofDocumentKey, String bankName, String branchName, String swiftCode) {
        public Register(Long marketId, String accountHolderName, Long bankId, Long branchId, String accountNumber,
                        String proofDocumentKey) {
            this(marketId, accountHolderName, bankId, branchId, accountNumber, proofDocumentKey, null, null, null);
        }
    }

    /** A rule the form should enforce; the server enforces the same rule. */
    public record FieldRule(String field, boolean required, Integer minLength, Integer maxLength, String pattern,
                            String note) {}

    public record BankOption(Long bankId, String code, String name, boolean branchRequired,
                             int accountNumberMinLength, int accountNumberMaxLength) {}

    public record BranchOption(Long branchId, String code, String name, String city) {}

    /** manualEntryAllowed: a user whose bank is not in banks (or when banks is empty) can type it instead. */
    public record Form(Long marketId, String countryCode, String currencyCode, List<FieldRule> fields,
                       List<BankOption> banks, boolean manualEntryAllowed) {}

    /**
     * Masked summary on a BANK_ACCOUNT payment method. verificationStatus: PENDING_VERIFICATION, VERIFIED or REJECTED.
     * rejectionReason is set only when REJECTED.
     */
    public record Summary(Long bankId, String bankCode, String bankName, Long branchId, String branchCode,
                          String branchName, String accountHolderName, String maskedAccountNumber,
                          String currencyCode, Long marketId, String verificationStatus, String rejectionReason,
                          Instant submittedAt, Instant reviewedAt, boolean proofUploaded, boolean manualEntry,
                          String swiftCode, String accountNumber) {
        /** accountNumber: full number, only in the owner's own payment-method reads; null everywhere else. */
        public Summary(Long bankId, String bankCode, String bankName, Long branchId, String branchCode, String branchName,
                       String accountHolderName, String maskedAccountNumber, String currencyCode, Long marketId,
                       String verificationStatus, String rejectionReason, Instant submittedAt, Instant reviewedAt,
                       boolean proofUploaded, boolean manualEntry, String swiftCode) {
            this(bankId, bankCode, bankName, branchId, branchCode, branchName, accountHolderName, maskedAccountNumber,
                    currencyCode, marketId, verificationStatus, rejectionReason, submittedAt, reviewedAt, proofUploaded,
                    manualEntry, swiftCode, null);
        }
        public Summary(Long bankId, String bankCode, String bankName, Long branchId, String branchCode, String branchName,
                       String accountHolderName, String maskedAccountNumber, String currencyCode, Long marketId,
                       String verificationStatus, String rejectionReason, Instant submittedAt, Instant reviewedAt,
                       boolean proofUploaded) {
            this(bankId, bankCode, bankName, branchId, branchCode, branchName, accountHolderName, maskedAccountNumber,
                    currencyCode, marketId, verificationStatus, rejectionReason, submittedAt, reviewedAt, proofUploaded,
                    false, null);
        }
    }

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

    /** swiftCode: optional bank-level SWIFT/BIC (8 or 11); an empty string clears it. */
    public record BankInput(String countryCode, String code, String name, String status, Boolean branchRequired,
                            Integer accountNumberMinLength, Integer accountNumberMaxLength, Integer displayOrder,
                            String swiftCode) {
        public BankInput(String countryCode, String code, String name, String status, Boolean branchRequired,
                         Integer accountNumberMinLength, Integer accountNumberMaxLength, Integer displayOrder) {
            this(countryCode, code, name, status, branchRequired, accountNumberMinLength, accountNumberMaxLength, displayOrder, null);
        }
    }

    public record BankView(Long bankId, String countryCode, String code, String name, String status,
                           boolean branchRequired, int accountNumberMinLength, int accountNumberMaxLength,
                           Integer displayOrder, long activeBranches, String swiftCode) {}

    /** swiftCode: optional SWIFT/BIC (8 or 11 letters or digits); an empty string clears it. */
    public record BranchInput(String code, String name, String city, String status, String swiftCode) {
        public BranchInput(String code, String name, String city, String status) { this(code, name, city, status, null); }
    }

    public record BranchView(Long branchId, Long bankId, String code, String name, String city, String status,
                             String swiftCode) {}

    public record ImportResult(int created, int updated, int unchanged) {}

    /** Whole-catalog import: bank and branch counts. */
    public record CatalogImportResult(int banksCreated, int banksUpdated, int banksUnchanged, int branchesCreated,
                                      int branchesUpdated, int branchesUnchanged) {}
}
