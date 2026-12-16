package com.jobhub.entity.engagement;

import com.jobhub.entity.CreatedEntity;
import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

/**
 * In-app notification inbox row. One row per visible booking event per recipient; the same user can hold separate
 * CUSTOMER and PROVIDER inboxes. {@code eventId} links back to the booking_dispatch_event that produced the row.
 */
@Entity
@Table(name = "notification",
        uniqueConstraints = @UniqueConstraint(name = "uk_notification_event", columnNames = "event_id"),
        indexes = {
                @Index(name = "idx_notification_inbox", columnList = "user_id,audience,notification_id"),
                @Index(name = "idx_notification_unread", columnList = "user_id,audience,is_read")})
@Getter
@Setter
@NoArgsConstructor
public class Notification extends CreatedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long notificationId;
    private Long userId;
    /** CUSTOMER or PROVIDER. */
    @Column(length = 20)
    private String audience;
    private String title;
    @Column(columnDefinition = "TEXT")
    private String message;
    private String notificationType;
    private String referenceType;
    private Long referenceId;
    private Long eventId;
    private Long requestId;
    private Long jobId;
    private Long offerId;
    @Column(length = 64, unique = true)
    private String noticeKey;
    @Column(columnDefinition = "TEXT")
    private String contextJson;
    private boolean isRead;
    private LocalDateTime readAt;
}
