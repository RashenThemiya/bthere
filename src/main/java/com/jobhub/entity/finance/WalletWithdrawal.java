package com.jobhub.entity.finance;

import com.jobhub.entity.CreatedEntity;
import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

/**
 * A withdrawal that a finance admin pays by bank transfer. Shares its id with the WITHDRAWAL {@link GatewayIntent}
 * (provider MANUAL_PAYOUT), which keeps the amount, bank account and the status wallet activity shows.
 * Status: PROCESSING (amount held in the wallet), PAYMASTER_GENERATED and PAYMENT_PROCESSING (in a Paymaster bank
 * file; see PaymasterService), PAID or REJECTED.
 */
@Entity @Getter @Setter @NoArgsConstructor
@Table(name = "wallet_withdrawal", indexes = {
        @Index(name = "idx_wallet_withdrawal_status", columnList = "status,intent_id"),
        @Index(name = "idx_wallet_withdrawal_user", columnList = "user_id,intent_id")})
public class WalletWithdrawal extends CreatedEntity {
    @Id @Column(name = "intent_id") private Long intentId;
    @Column(name = "user_id", nullable = false) private Long userId;
    /** CUSTOMER or PROVIDER: who asked, so finance can tell refunds from earnings. */
    @Column(nullable = false, length = 16) private String accountType;
    /** Wallet funding mode at request time; MOCK and sandbox modes are test money and must not be transferred. */
    @Column(nullable = false, length = 32) private String fundingMode;
    @Column(nullable = false, length = 24) private String status;
    @Column(length = 100) private String bankReference;
    @Column(length = 500) private String rejectionReason;
    private Long processedByUserId;
    private Instant processedAt;
    /** The Paymaster file this withdrawal is in, while PAYMASTER_GENERATED, PAYMENT_PROCESSING or PAID through it. */
    private Long paymasterFileId;
}
