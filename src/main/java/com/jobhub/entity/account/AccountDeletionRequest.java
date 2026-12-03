package com.jobhub.entity.account;

import com.jobhub.entity.AuditedEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * A user's request to delete their account. PENDING until {@code scheduledFor}; then the deletion worker
 * anonymises the account (COMPLETED) once nothing blocks it. The user may cancel while PENDING (CANCELLED).
 */
@Entity
@Table(name = "account_deletion_request",
        indexes = {@Index(name = "idx_account_deletion_user", columnList = "user_id"),
                @Index(name = "idx_account_deletion_due", columnList = "status, scheduled_for")})
@Getter
@Setter
@NoArgsConstructor
public class AccountDeletionRequest extends AuditedEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long requestId;
    @Column(nullable = false)
    private Long userId;
    @Column(nullable = false, length = 20)
    private String status;
    @Column(length = 500)
    private String reason;
    @Column(nullable = false)
    private LocalDateTime requestedAt;
    @Column(nullable = false)
    private LocalDateTime scheduledFor;
    private LocalDateTime cancelledAt;
    private LocalDateTime completedAt;
    /** Last time the worker found blockers at or after the scheduled time, and which (comma-separated codes). */
    private LocalDateTime lastBlockedAt;
    @Column(length = 255)
    private String lastBlockers;
}
