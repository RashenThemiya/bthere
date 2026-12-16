package com.jobhub.entity.engagement;
import com.jobhub.entity.CreatedEntity;
import jakarta.persistence.*;
import lombok.*;

/** Minimal event-consumption receipt survives inbox dismissal; account deletion and retention remove it. */
@Entity @Table(name="notification_deduplication") @Getter @Setter @NoArgsConstructor
public class NotificationDeduplication extends CreatedEntity {
    @Id @Column(length=64) private String noticeKey;
    @Column(nullable=false) private Long userId;
}
