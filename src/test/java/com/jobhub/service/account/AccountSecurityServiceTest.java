package com.jobhub.service.account;

import com.jobhub.dto.account.AccountApi.PasswordChange;
import com.jobhub.entity.auth.LoginHistory;
import com.jobhub.entity.auth.User;
import com.jobhub.entity.auth.UserAuthProvider;
import com.jobhub.entity.auth.UserSession;
import com.jobhub.exception.ConflictException;
import com.jobhub.exception.InvalidFieldsException;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.exception.TooManyRequestsException;
import com.jobhub.repository.account.AccountDeletionRequestRepository;
import com.jobhub.repository.auth.*;
import com.jobhub.security.AuthenticatedUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AccountSecurityServiceTest {
    @Mock UserRepository users;
    @Mock UserAuthProviderRepository authProviders;
    @Mock UserSessionRepository sessions;
    @Mock UserDeviceRepository devices;
    @Mock AccountDeletionRequestRepository deletions;
    @Mock PasswordEncoder encoder;
    @Mock LoginHistoryRepository history;
    AccountSecurityService service;
    User user;
    UserSession current, other, expired;
    AuthenticatedUser principal;

    @BeforeEach
    void setUp() {
        service = new AccountSecurityService(users, authProviders, sessions, devices, deletions, encoder,
                new Reauthentication(encoder, history));
        user = new User(); user.setUserId(3L); user.setUsername("nimal"); user.setEmail("n@example.com");
        user.setPasswordHash("hash"); user.setPhoneNumber("+94771234567"); user.setPhoneVerified(true);
        when(users.findById(3L)).thenReturn(Optional.of(user));
        current = session(10L, LocalDateTime.now().plusDays(5));
        other = session(11L, LocalDateTime.now().plusDays(5));
        expired = session(12L, LocalDateTime.now().minusMinutes(1));
        when(sessions.findAllByUserIdAndRevokedAtIsNull(3L)).thenReturn(List.of(current, other, expired));
        when(encoder.matches("old-password", "hash")).thenReturn(true);
        when(encoder.encode("new-password-1")).thenReturn("new-hash");
        principal = new AuthenticatedUser(3L, "nimal", "n@example.com", "ACTIVE", List.of("SERVICE_PROVIDER"), 10L);
    }

    private UserSession session(Long id, LocalDateTime expiresAt) {
        UserSession s = new UserSession(); s.setSessionId(id); s.setUserId(3L); s.setExpiresAt(expiresAt);
        s.setIpAddress("203.0.113.42"); s.setLastUsedAt(LocalDateTime.now());
        return s;
    }

    @Test
    void overviewListsLoginMethodsAndActiveSessions() {
        UserAuthProvider google = new UserAuthProvider(); google.setProvider("GOOGLE");
        when(authProviders.findAllByUserId(3L)).thenReturn(List.of(google));
        var s = service.security(3L);
        assertThat(s.loginMethods()).containsExactly("PASSWORD", "PHONE_OTP", "GOOGLE");
        assertThat(s.activeSessions()).isEqualTo(2);
        assertThat(s.accountDeletionStatus()).isEqualTo("NONE");
    }

    @Test
    void passwordChangeKeepsCurrentSessionAndRevokesOthers() {
        var result = service.changePassword(principal, new PasswordChange("old-password", "new-password-1", null), "1.2.3.4", "ua");
        assertThat(user.getPasswordHash()).isEqualTo("new-hash");
        assertThat(user.getPasswordChangedAt()).isNotNull();
        assertThat(result.otherSessionsRevoked()).isEqualTo(1);
        assertThat(other.getRevokedAt()).isNotNull();
        assertThat(current.getRevokedAt()).isNull();
    }

    @Test
    void wrongCurrentPasswordIsRecordedAndCoded() {
        assertThatThrownBy(() -> service.changePassword(principal, new PasswordChange("bad", "new-password-1", true), "1.2.3.4", "ua"))
                .isInstanceOfSatisfying(InvalidFieldsException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("CURRENT_PASSWORD_INCORRECT");
                    assertThat(e.getErrors()).containsKey("currentPassword");
                });
        verify(history).save(any(LoginHistory.class));
        assertThat(user.getPasswordHash()).isEqualTo("hash");
    }

    @Test
    void tooManyWrongPasswordsIs429() {
        when(history.countByUserIdAndProviderAndStatusAndCreatedAtAfter(eq(3L), eq("REAUTH"), eq("FAILED"), any())).thenReturn(5L);
        assertThatThrownBy(() -> service.changePassword(principal, new PasswordChange("old-password", "new-password-1", true), null, null))
                .isInstanceOf(TooManyRequestsException.class).extracting("code").isEqualTo("REAUTH_RATE_LIMITED");
    }

    @Test
    void passwordlessAccountAndUnchangedPasswordAreRejected() {
        when(encoder.matches("old-password", "hash")).thenReturn(true);
        assertThatThrownBy(() -> service.changePassword(principal, new PasswordChange("old-password", "old-password", true), null, null))
                .extracting("code").isEqualTo("PASSWORD_UNCHANGED");
        user.setPasswordHash(null);
        assertThatThrownBy(() -> service.changePassword(principal, new PasswordChange("x", "new-password-1", true), null, null))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("PASSWORD_NOT_SET");
    }

    @Test
    void sessionsMarkCurrentAndMaskIp() {
        var list = service.sessions(principal);
        assertThat(list.sessions()).hasSize(2);
        assertThat(list.sessions().get(0).current()).isTrue();
        assertThat(list.sessions().get(0).ipAddress()).isEqualTo("203.0.113.x");
        assertThat(AccountSecurityService.maskIp("2001:db8:1:2::5")).isEqualTo("2001:db8:1:x");
    }

    @Test
    void revokeRules() {
        assertThatThrownBy(() -> service.revoke(principal, 10L)).extracting("code").isEqualTo("CANNOT_REVOKE_CURRENT_SESSION");
        when(sessions.findById(99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.revoke(principal, 99L)).isInstanceOf(ResourceNotFoundException.class)
                .extracting("code").isEqualTo("SESSION_NOT_FOUND");
        UserSession foreign = session(50L, LocalDateTime.now().plusDays(1)); foreign.setUserId(4L);
        when(sessions.findById(50L)).thenReturn(Optional.of(foreign));
        assertThatThrownBy(() -> service.revoke(principal, 50L)).isInstanceOf(ResourceNotFoundException.class);
        when(sessions.findById(11L)).thenReturn(Optional.of(other));
        service.revoke(principal, 11L);
        assertThat(other.getRevokedAt()).isNotNull();

        var legacy = new AuthenticatedUser(3L, "nimal", null, "ACTIVE", List.of("CUSTOMER"));
        assertThatThrownBy(() -> service.revokeOthers(legacy)).extracting("code").isEqualTo("CURRENT_SESSION_UNKNOWN");
    }
}
