package com.jobhub.entity.auth;

import com.jobhub.entity.CreatedEntity;
import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@Table(
        name = "user_session",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_user_session_refresh_hash",
                columnNames = "refresh_token_hash"
        )
)
@Getter
@Setter
@NoArgsConstructor
public class UserSession extends CreatedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long sessionId;
    private Long userId;
    private Long deviceId;
    private String refreshTokenHash;
    private String ipAddress;
    @Column(length = 1024)
    private String userAgent;
    private LocalDateTime expiresAt;
    private LocalDateTime lastUsedAt;
    private LocalDateTime revokedAt;
    /** Fresh phone possession proof for initial password setup; refresh must never renew this timestamp. */
    private LocalDateTime phoneOtpVerifiedAt;
    @Column(length = 16)
    private String phoneOtpVerifiedNumber;
    private LocalDateTime phoneOtpSetupAuthorizedAt;
}

