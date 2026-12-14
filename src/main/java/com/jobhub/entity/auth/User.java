package com.jobhub.entity.auth;

import com.jobhub.entity.AuditedEntity;
import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(
        name = "user",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_user_username", columnNames = "username"),
                @UniqueConstraint(name = "uk_user_email", columnNames = "email"),
                @UniqueConstraint(name = "uk_user_phone", columnNames = "phone_number")
        }
)
@Getter
@Setter
@NoArgsConstructor
public class User extends AuditedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long userId;
    private String username;
    private String email;
    private String phoneNumber;
    private String passwordHash;
    private boolean emailVerified;
    private boolean phoneVerified;
    private String status;
    private LocalDateTime lastLoginAt;
    /** Set when the user changes their password; null if never changed since this field was added. */
    private LocalDateTime passwordChangedAt;
    /** Only new Provider registrations opt in. Never backfill existing users into the new onboarding gate. */
    @Column(nullable=false)
    private boolean providerOnboardingRequired;
}

