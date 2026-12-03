package com.jobhub.entity.support;

import com.jobhub.entity.CreatedEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** One message on a support ticket. authorType USER or SUPPORT; the support agent's identity is never sent to the user. */
@Entity
@Table(name = "support_ticket_message", indexes = @Index(name = "idx_support_message_ticket", columnList = "ticket_id, message_id"))
@Getter
@Setter
@NoArgsConstructor
public class SupportTicketMessage extends CreatedEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long messageId;
    @Column(nullable = false)
    private Long ticketId;
    @Column(nullable = false, length = 10)
    private String authorType;
    @Column(nullable = false)
    private Long authorUserId;
    @Column(nullable = false, columnDefinition = "TEXT")
    private String body;
}
