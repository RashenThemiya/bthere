package com.jobhub.entity.support;

import com.jobhub.entity.AuditedEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** A support request raised by a customer or provider. Status: OPEN, IN_PROGRESS, AWAITING_USER, RESOLVED, CLOSED. */
@Entity
@Table(name = "support_ticket",
        uniqueConstraints = @UniqueConstraint(name = "uk_support_ticket_idempotency", columnNames = {"user_id", "idempotency_key"}),
        indexes = {@Index(name = "idx_support_ticket_user", columnList = "user_id, ticket_id"),
                @Index(name = "idx_support_ticket_status", columnList = "status, last_message_at")})
@Getter
@Setter
@NoArgsConstructor
public class SupportTicket extends AuditedEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long ticketId;
    @Version
    private Long version;
    @Column(nullable = false)
    private Long userId;
    /** CUSTOMER or SERVICE_PROVIDER: the app the request came from. */
    @Column(nullable = false, length = 20)
    private String audience;
    private Long marketId;
    @Column(nullable = false, length = 30)
    private String category;
    @Column(nullable = false, length = 150)
    private String subject;
    private Long bookingId;
    @Column(nullable = false, length = 20)
    private String status;
    @Column(length = 100)
    private String idempotencyKey;
    @Column(nullable = false)
    private LocalDateTime lastMessageAt;
    /** USER or SUPPORT. */
    @Column(nullable = false, length = 10)
    private String lastMessageBy;
    /** Support replies the user has not opened yet; reset when the user opens the ticket. */
    private int unreadReplies;
    private LocalDateTime resolvedAt;
    private LocalDateTime closedAt;
}
