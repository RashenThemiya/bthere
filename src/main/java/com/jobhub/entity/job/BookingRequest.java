package com.jobhub.entity.job;

import com.jobhub.entity.AuditedEntity;
import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

@Entity @Table(name = "booking_request", indexes = {
        @Index(name="idx_booking_request_status",columnList="status,expires_at"),
        @Index(name="idx_booking_request_confirmation",columnList="status,confirmation_expires_at"),
        @Index(name="idx_booking_request_payment",columnList="status,payment_started_at"),
        @Index(name="idx_booking_request_extends",columnList="extends_job_id")}, uniqueConstraints = {
        @UniqueConstraint(name = "uk_booking_request_key", columnNames = {"user_id", "idempotency_key"}),
        @UniqueConstraint(name = "uk_booking_request_order", columnNames = "payment_order_id")})
@Getter @Setter @NoArgsConstructor
public class BookingRequest extends AuditedEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long requestId;
    @Version private Long version;
    private Long userId;
    @Column(length = 100) private String idempotencyKey;
    private String payloadHash;
    private Long optionId;
    private Long marketId;
    private String selectionMode;
    @Column(columnDefinition = "LONGTEXT") private String payloadJson;
    @Column(columnDefinition = "LONGTEXT") private String candidatesJson;
    private int nextCandidate;
    private Long retryOfRequestId;
    private String status;
    /** Cause of a terminal outcome, when recorded. Null for older or non-terminal requests. */
    private String outcomeReason;
    private java.math.BigDecimal quotedAmount;
    @Column(precision=5,scale=2) private java.math.BigDecimal platformFeePercentage;
    private java.math.BigDecimal platformFee;
    private java.math.BigDecimal providerEarnings;
    /** Extra the customer added on retry; already included in quotedAmount and providerEarnings, never charged a fee. */
    @Column(precision = 12, scale = 2)
    private java.math.BigDecimal extraAmount;
    /** Set when this request extends an existing booking (that job id); its job starts at that booking's end. */
    private Long extendsJobId;
    private String currencyCode;
    @Column(unique=true) private Long jobId;
    private Instant expiresAt;
    private Instant confirmationExpiresAt;
    private Instant paymentDeadlineLimit;
    /** Set once, on the first failed payment attempt; starts the single 1-hour retry window. */
    private Instant paymentRetryStartedAt;
    private Instant paymentStartedAt;
    /** Shared retry lease for the auto-cancel worker. */
    private Instant autoCancelRetryAt;
    @Column(length = 100) private String paymentOrderId;
    @Column(length = 100) private String gatewayPaymentId;
    private String paymentStatus;
    private String paymentFundingMode;
    private String settlementStatus;
    private Long settlementOperationId;
    /** Refund policy in force when the booking was confirmed; cancellations use it even after the policy changes. */
    private Long refundPolicyId;
    private String checkoutMethod;
    @Column(columnDefinition = "TEXT") private String checkoutJson;
    private String startCode;
    private int startAttempts;
    private Instant codeExpiresAt;
}
