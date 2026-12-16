package com.jobhub.entity.engagement;
import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

/** Mapped for schema validation as well as legacy Hibernate upgrade compatibility; workers use explicit row locks. */
@Entity @Table(name="notification_push_delivery",indexes=@Index(name="ix_notice_delivery_due",columnList="state,next_attempt_at"))
@Getter @Setter @NoArgsConstructor
public class NotificationPushWork {
    @Id private Long notificationId;
    @MapsId @OneToOne(fetch=FetchType.LAZY) @JoinColumn(name="notification_id")
    @org.hibernate.annotations.OnDelete(action=org.hibernate.annotations.OnDeleteAction.CASCADE)
    private Notification notification;
    @Column(nullable=false,length=20) private String state;
    @Column(nullable=false) private int attempts;
    @Column(nullable=false) private LocalDateTime nextAttemptAt;
    @Column(nullable=false) private LocalDateTime expiresAt;
    @Column(nullable=false,length=512) private String deliveredDeviceIds;
}
