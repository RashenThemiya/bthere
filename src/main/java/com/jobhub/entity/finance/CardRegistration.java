package com.jobhub.entity.finance;

import com.jobhub.entity.CreatedEntity;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.UpdateTimestamp;
import java.time.Instant;
import java.time.LocalDateTime;

/**
 * One standalone add-card attempt (Genie LKR 1.00 page). Status: PENDING, SUCCEEDED, DUPLICATE, FAILED, CANCELLED, EXPIRED.
 * No card details are stored; knownCardIds is the comma-separated list of the user's Genie token ids before the attempt,
 * so the new card can be told apart afterwards.
 */
@Entity @Getter @Setter @NoArgsConstructor
@Table(name = "card_registration",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_card_registration_local", columnNames = "local_id"),
                @UniqueConstraint(name = "uk_card_registration_transaction", columnNames = "genie_transaction_id"),
                @UniqueConstraint(name = "uk_card_registration_user_key", columnNames = {"user_id", "idempotency_key"})},
        indexes = {
                @Index(name = "idx_card_registration_user_status", columnList = "user_id,status"),
                @Index(name = "idx_card_registration_status_expiry", columnList = "status,expires_at")})
public class CardRegistration extends CreatedEntity {
    public static final String PENDING = "PENDING", SUCCEEDED = "SUCCEEDED", DUPLICATE = "DUPLICATE",
            FAILED = "FAILED", CANCELLED = "CANCELLED", EXPIRED = "EXPIRED";

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long registrationId;
    @Version private Long version;
    @Column(name = "user_id", nullable = false) private Long userId;
    @Column(name = "local_id", nullable = false, length = 64) private String localId;
    @Column(name = "genie_transaction_id", length = 64) private String genieTransactionId;
    @Column(nullable = false, length = 20) private String fundingMode;
    @Column(name = "idempotency_key", length = 100) private String idempotencyKey;
    @Column(nullable = false, length = 20) private String status;
    @Column(length = 64) private String cardId;
    @Column(columnDefinition = "TEXT") private String knownCardIds;
    @Column(length = 512) private String checkoutUrl;
    @Column(nullable = false) private Instant expiresAt;
    private Instant completedAt;
    @UpdateTimestamp private LocalDateTime updatedAt;
}
