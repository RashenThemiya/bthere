package com.jobhub.entity.finance;

import com.jobhub.entity.AuditedEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * Payout bank details of one BANK_TRANSFER {@link PaymentInstrument} (same id). The account number is stored only
 * encrypted; last4 is for display and the keyed fingerprint finds duplicates without decrypting.
 */
@Entity @Getter @Setter @NoArgsConstructor
@Table(name = "bank_account_detail",
        indexes = @Index(name = "idx_bank_account_fingerprint", columnList = "account_number_fingerprint"))
public class BankAccountDetail extends AuditedEntity {
    @Id
    private Long methodId;
    @Column(nullable = false)
    private Long marketId;
    @Column(length = 2, nullable = false)
    private String countryCode;
    @Column(length = 3, nullable = false)
    private String currencyCode;
    /** Catalog bank; null when the user typed a bank that is not listed (manualBankName). */
    private Long bankId;
    @Column(length = 100)
    private String manualBankName;
    @Column(length = 150)
    private String manualBranchName;
    @Column(length = 11)
    private String manualSwiftCode;
    private Long branchId;
    @Column(length = 100, nullable = false)
    private String accountHolderName;
    @Column(columnDefinition = "TEXT", nullable = false)
    private String accountNumberCiphertext;
    @Column(length = 4, nullable = false)
    private String accountNumberLast4;
    @Column(length = 64, nullable = false)
    private String accountNumberFingerprint;
    @Column(nullable = false)
    private Instant submittedAt;
    private Long reviewedByUserId;
    private Instant reviewedAt;
    @Column(length = 500)
    private String rejectionReason;
    /** Private storage key of the passbook first page or bank statement the user uploaded as proof. */
    @Column(length = 255)
    private String proofDocumentKey;
    @Column(length = 50)
    private String proofContentType;
}
