package com.jobhub.service.account;

import com.jobhub.dto.account.AccountApi.*;
import com.jobhub.entity.auth.User;
import com.jobhub.entity.auth.UserSession;
import com.jobhub.exception.ConflictException;
import com.jobhub.exception.InvalidFieldsException;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.repository.account.AccountDeletionRequestRepository;
import com.jobhub.repository.auth.UserAuthProviderRepository;
import com.jobhub.repository.auth.UserDeviceRepository;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.auth.UserSessionRepository;
import com.jobhub.security.AuthenticatedUser;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

/** Security overview, password change and session management for the signed-in customer or provider. */
@Service
@RequiredArgsConstructor
public class AccountSecurityService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.jobhub.service.engagement.BusinessNotices notices;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.jobhub.service.engagement.DeviceSessionLifecycle deviceLifecycle;
    private final UserRepository users;
    private final UserAuthProviderRepository authProviders;
    private final UserSessionRepository sessions;
    private final UserDeviceRepository devices;
    private final AccountDeletionRequestRepository deletions;
    private final PasswordEncoder passwordEncoder;
    private final Reauthentication reauthentication;

    @Transactional(readOnly = true)
    public Security security(Long userId) {
        User u = user(userId);
        List<String> methods = new ArrayList<>();
        if (u.getPasswordHash() != null) methods.add("PASSWORD");
        if (u.getPhoneNumber() != null) methods.add("PHONE_OTP");
        if (authProviders.findAllByUserId(userId).stream().anyMatch(p -> "GOOGLE".equals(p.getProvider()))) methods.add("GOOGLE");
        String deletion = deletions.findFirstByUserIdOrderByRequestIdDesc(userId).map(r -> r.getStatus()).orElse("NONE");
        return new Security(u.getUserId(), u.getUsername(), u.getEmail(), u.isEmailVerified(), u.getPhoneNumber(),
                u.isPhoneVerified(), u.getPasswordHash() != null, methods, instant(u.getPasswordChangedAt()),
                instant(u.getLastLoginAt()), active(userId).size(), deletion);
    }

    /** Wrong-password attempts must be recorded, so a 400 does not roll the transaction back. */
    @Transactional(noRollbackFor = IllegalArgumentException.class)
    public PasswordChanged changePassword(AuthenticatedUser principal, PasswordChange in, String ip, String userAgent) {
        User u = user(principal.id());
        if (u.getPasswordHash() == null) {
            throw new ConflictException("This account signs in without a password", "PASSWORD_NOT_SET");
        }
        reauthentication.verify(u, in.currentPassword(), ip, userAgent);
        com.jobhub.service.auth.PasswordRules.validate(in.newPassword(),"newPassword");
        if (in.newPassword().isBlank()) {
            throw new InvalidFieldsException("New password must not be blank", "VALIDATION_FAILED",
                    Map.of("newPassword", "New password must not be blank"));
        }
        if (passwordEncoder.matches(in.newPassword(), u.getPasswordHash())) {
            String message = "New password must be different from the current password";
            throw new InvalidFieldsException(message, "PASSWORD_UNCHANGED", Map.of("newPassword", message));
        }
        LocalDateTime now = LocalDateTime.now();
        u.setPasswordHash(passwordEncoder.encode(in.newPassword()));
        u.setPasswordChangedAt(now);
        users.save(u);
        int revoked = 0;
        if (!Boolean.FALSE.equals(in.signOutOtherSessions())) {
            // Without a session id (token issued before session binding) the current session cannot be told
            // apart, so every session is signed out; the app signs in again when its access token expires.
            revoked = revoke(active(u.getUserId()).stream()
                    .filter(s -> !s.getSessionId().equals(principal.sessionId())).toList(), now);
        }
        if(notices!=null)notices.account(u.getUserId(),"SECURITY_UPDATED","USER",u.getUserId(),"password:"+u.getUserId()+":"+now,java.util.Map.of());
        return new PasswordChanged(instant(now), revoked);
    }

    @Transactional(readOnly = true)
    public Sessions sessions(AuthenticatedUser principal) {
        List<UserSession> list = new ArrayList<>(active(principal.id()));
        list.sort(Comparator.comparing((UserSession s) -> s.getSessionId().equals(principal.sessionId())).reversed()
                .thenComparing(UserSession::getLastUsedAt, Comparator.nullsLast(Comparator.reverseOrder())));
        Map<Long, com.jobhub.entity.auth.UserDevice> byId = new HashMap<>();
        Set<Long> deviceIds = new HashSet<>();
        list.forEach(s -> { if (s.getDeviceId() != null) deviceIds.add(s.getDeviceId()); });
        if (!deviceIds.isEmpty()) devices.findAllById(deviceIds).forEach(d -> byId.put(d.getDeviceId(), d));
        return new Sessions(list.stream().map(s -> {
            var device = s.getDeviceId() == null ? null : byId.get(s.getDeviceId());
            return new Session(s.getSessionId(), s.getSessionId().equals(principal.sessionId()),
                    device == null ? null : device.getDeviceName(), device == null ? null : device.getPlatform(),
                    truncate(s.getUserAgent(), 255), maskIp(s.getIpAddress()), instant(s.getCreatedAt()),
                    instant(s.getLastUsedAt()), instant(s.getExpiresAt()));
        }).toList(), principal.sessionId() != null);
    }

    @Transactional
    public void revoke(AuthenticatedUser principal, Long sessionId) {
        requireCurrentKnown(principal);
        if (sessionId.equals(principal.sessionId())) {
            throw new ConflictException("Use sign out to end the current session", "CANNOT_REVOKE_CURRENT_SESSION");
        }
        UserSession s = sessions.findById(sessionId)
                .filter(x -> principal.id().equals(x.getUserId()) && x.getRevokedAt() == null
                        && x.getExpiresAt() != null && x.getExpiresAt().isAfter(LocalDateTime.now()))
                .orElseThrow(() -> new ResourceNotFoundException("Session not found", "SESSION_NOT_FOUND"));
        revoke(List.of(s), LocalDateTime.now());
    }

    @Transactional
    public Revoked revokeOthers(AuthenticatedUser principal) {
        requireCurrentKnown(principal);
        return new Revoked(revoke(active(principal.id()).stream()
                .filter(s -> !s.getSessionId().equals(principal.sessionId())).toList(), LocalDateTime.now()));
    }

    private static void requireCurrentKnown(AuthenticatedUser principal) {
        if (principal.sessionId() == null) {
            throw new ConflictException("Refresh the access token and retry", "CURRENT_SESSION_UNKNOWN");
        }
    }

    private int revoke(List<UserSession> list, LocalDateTime now) {
        if(deviceLifecycle!=null)list.forEach(deviceLifecycle::revoke);
        list.forEach(s -> s.setRevokedAt(now));
        sessions.saveAll(list);
        return list.size();
    }

    private List<UserSession> active(Long userId) {
        LocalDateTime now = LocalDateTime.now();
        return sessions.findAllByUserIdAndRevokedAtIsNull(userId).stream()
                .filter(s -> s.getExpiresAt() != null && s.getExpiresAt().isAfter(now)).toList();
    }

    private User user(Long userId) {
        return users.findById(userId).orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }

    /** 203.0.113.42 → 203.0.113.x; IPv6 keeps the first three groups. */
    static String maskIp(String ip) {
        if (ip == null || ip.isBlank()) return null;
        if (ip.contains(":")) {
            String[] parts = ip.split(":");
            return parts.length >= 3 ? parts[0] + ":" + parts[1] + ":" + parts[2] + ":x" : "x";
        }
        int dot = ip.lastIndexOf('.');
        return dot < 0 ? "x" : ip.substring(0, dot) + ".x";
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }

    static Instant instant(LocalDateTime value) {
        return value == null ? null : value.atZone(ZoneId.systemDefault()).toInstant();
    }
}
