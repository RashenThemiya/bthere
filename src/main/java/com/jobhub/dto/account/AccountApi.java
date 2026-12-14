package com.jobhub.dto.account;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;

/** Signed-in user: security overview, password, sessions and account deletion. See docs/HELP_PRIVACY_SECURITY_API.md. */
public final class AccountApi {
    private AccountApi() {}

    public record Security(Long userId, String username, String email, boolean emailVerified, String phoneNumber,
                           boolean phoneVerified, boolean hasPassword, List<String> loginMethods,
                           Instant passwordChangedAt, Instant lastLoginAt, int activeSessions,
                           String accountDeletionStatus) {}

    public record PasswordChange(
            @NotBlank(message = "Current password is required")
            @Size(max = 72, message = "Current password must not exceed 72 characters")
            String currentPassword,
            @NotBlank(message = "New password is required")
            @Size(min = 10, max = 72, message = "Password must contain between 10 and 72 characters")
            String newPassword,
            /** Default true: every other session is signed out. The session making this call stays signed in. */
            Boolean signOutOtherSessions
    ) {
        @Override public String toString() { return "PasswordChange[REDACTED]"; }
    }

    public record PasswordChanged(Instant passwordChangedAt, int otherSessionsRevoked) {}

    /** ipAddress is masked (last IPv4 octet / last IPv6 groups hidden). */
    public record Session(Long sessionId, boolean current, String deviceName, String platform, String userAgent,
                          String ipAddress, Instant signedInAt, Instant lastActiveAt, Instant expiresAt) {}

    public record Sessions(List<Session> sessions, boolean currentSessionKnown) {}

    public record Revoked(int revoked) {}

    public record DeletionRequest(
            @Size(max = 500, message = "Reason must not exceed 500 characters")
            String reason,
            /** Required for accounts that sign in with a password. */
            @Size(max = 72, message = "Current password must not exceed 72 characters")
            String currentPassword
    ) {}

    public record Blocker(String code, long count, String message) {}

    /**
     * status: NONE (never requested), PENDING, CANCELLED. canRequest is true when status is not PENDING and nothing
     * blocks a new request right now.
     */
    public record Deletion(String status, Long requestId, Instant requestedAt, Instant scheduledFor,
                           Instant cancelledAt, int waitingPeriodDays, boolean canRequest, List<Blocker> blockers) {}
}
