package com.jobhub.service.account;

import com.jobhub.entity.auth.LoginHistory;
import com.jobhub.entity.auth.User;
import com.jobhub.exception.InvalidFieldsException;
import com.jobhub.exception.TooManyRequestsException;
import com.jobhub.repository.auth.LoginHistoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * Confirms the current password before a sensitive change (password change, account deletion). Wrong passwords
 * are recorded in login_history (provider REAUTH) and throttled. The password itself is never stored or logged.
 * Callers must not roll back on IllegalArgumentException, or the failure record is lost.
 */
@Component
@RequiredArgsConstructor
public class Reauthentication {
    static final String PROVIDER = "REAUTH";
    static final int MAX_FAILURES = 5;
    static final int WINDOW_MINUTES = 15;

    private final PasswordEncoder passwordEncoder;
    private final LoginHistoryRepository history;

    /** Does nothing for accounts without a password (phone-OTP / Google). */
    public void verify(User user, String currentPassword, String ip, String userAgent) {
        if (user.getPasswordHash() == null) return;
        if (currentPassword == null || currentPassword.isEmpty()) {
            throw field("Current password is required", "CURRENT_PASSWORD_REQUIRED");
        }
        long failures = history.countByUserIdAndProviderAndStatusAndCreatedAtAfter(user.getUserId(), PROVIDER, "FAILED",
                LocalDateTime.now().minusMinutes(WINDOW_MINUTES));
        if (failures >= MAX_FAILURES) {
            throw new TooManyRequestsException("Too many incorrect password attempts; try again later",
                    WINDOW_MINUTES * 60L, "REAUTH_RATE_LIMITED");
        }
        if (!passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
            LoginHistory failure = new LoginHistory();
            failure.setUserId(user.getUserId());
            failure.setProvider(PROVIDER);
            failure.setStatus("FAILED");
            failure.setFailureReason("CURRENT_PASSWORD_INCORRECT");
            failure.setIpAddress(ip);
            failure.setUserAgent(userAgent == null ? null : userAgent.substring(0, Math.min(userAgent.length(), 255)));
            history.save(failure);
            throw field("Current password is incorrect", "CURRENT_PASSWORD_INCORRECT");
        }
    }

    private static InvalidFieldsException field(String message, String code) {
        return new InvalidFieldsException(message, code, Map.of("currentPassword", message));
    }
}
