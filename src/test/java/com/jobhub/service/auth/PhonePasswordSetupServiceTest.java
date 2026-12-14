package com.jobhub.service.auth;

import com.jobhub.dto.auth.PhonePasswordSetupRequest;
import com.jobhub.entity.auth.*;
import com.jobhub.exception.*;
import com.jobhub.repository.auth.*;
import com.jobhub.security.AuthenticatedUser;
import org.junit.jupiter.api.*;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.time.LocalDateTime;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PhonePasswordSetupServiceTest {
    UserRepository users; UserSessionRepository sessions; PasswordEncoder passwords;
    PhoneCredentialAuthorizations grants; AuthenticationLimits limits;
    PhonePasswordSetupService service; User user; UserSession session; AuthenticatedUser principal;
    @BeforeEach void setup() {
        users=mock(UserRepository.class); sessions=mock(UserSessionRepository.class); passwords=mock(PasswordEncoder.class);
        grants=mock(PhoneCredentialAuthorizations.class); limits=mock(AuthenticationLimits.class);
        service=new PhonePasswordSetupService(users,sessions,passwords,grants,limits);
        user=new User(); user.setUserId(42L); user.setUsername("existing"); user.setStatus("ACTIVE"); user.setPhoneNumber("+94771234567"); user.setPhoneVerified(true);
        session=new UserSession(); session.setSessionId(7L); session.setUserId(42L); session.setExpiresAt(LocalDateTime.now().plusDays(1));
        session.setPhoneOtpVerifiedNumber(user.getPhoneNumber()); session.setPhoneOtpVerifiedAt(LocalDateTime.now().minusSeconds(20));
        principal=new AuthenticatedUser(42L,"existing",null,"ACTIVE",List.of("SERVICE_PROVIDER"),7L);
        when(users.findById(42L)).thenReturn(Optional.of(user)); when(users.lockById(42L)).thenReturn(Optional.of(user));
        when(sessions.lockById(7L)).thenReturn(Optional.of(session)); when(sessions.findById(7L)).thenReturn(Optional.of(session));
        when(sessions.findAllByUserIdAndRevokedAtIsNull(42L)).thenReturn(List.of(session));
        when(grants.consume(PhoneCredentialAuthorizations.SETUP,"grant",42L)).thenReturn(user);
    }
    PhonePasswordSetupRequest request() { return new PhonePasswordSetupRequest("grant","ExamplePassword123!"); }
    @Test void initializesCredentialOnSameAccountKeepsCurrentAndRevokesOtherSessions() {
        var other=new UserSession(); other.setSessionId(8L); other.setUserId(42L); other.setExpiresAt(LocalDateTime.now().plusDays(1));
        when(sessions.findAllByUserIdAndRevokedAtIsNull(42L)).thenReturn(List.of(session,other)); when(passwords.encode(request().newPassword())).thenReturn("encoded");
        var response=service.setup(principal,request());
        assertThat(user.getUserId()).isEqualTo(42L); assertThat(user.getPasswordHash()).isEqualTo("encoded");
        assertThat(session.getRevokedAt()).isNull(); assertThat(other.getRevokedAt()).isNotNull(); assertThat(response.otherSessionsRevoked()).isEqualTo(1);
    }
    @Test void authorizationConsumesRecentProof() {
        service.authorize(principal); assertThat(session.getPhoneOtpSetupAuthorizedAt()).isNotNull();
        verify(grants).issue(PhoneCredentialAuthorizations.SETUP,user); rejectAuthorization();
    }
    @Test void cannotOverwriteExistingPassword() {
        user.setPasswordHash("original");
        assertThatThrownBy(() -> service.setup(principal,request())).isInstanceOf(ConflictException.class).extracting("code").isEqualTo("PASSWORD_ALREADY_SET");
        assertThat(user.getPasswordHash()).isEqualTo("original"); verifyNoInteractions(passwords);
    }
    @Test void rejectsOldOrMissingProof() {
        session.setPhoneOtpVerifiedAt(LocalDateTime.now().minusMinutes(6)); rejectAuthorization(); session.setPhoneOtpVerifiedAt(null); rejectAuthorization();
    }
    @Test void rejectsRevokedExpiredAndForeignSessions() {
        session.setRevokedAt(LocalDateTime.now()); rejectAuthorization(); session.setRevokedAt(null);
        session.setExpiresAt(LocalDateTime.now().minusSeconds(1)); rejectAuthorization(); session.setExpiresAt(LocalDateTime.now().plusDays(1)); session.setUserId(43L); rejectAuthorization();
    }
    @Test void rejectsChangedUnverifiedPhoneAndLegacyToken() {
        user.setPhoneNumber("+94770000000"); rejectAuthorization(); user.setPhoneNumber(session.getPhoneOtpVerifiedNumber()); user.setPhoneVerified(false); rejectAuthorization(); user.setPhoneVerified(true);
        principal=new AuthenticatedUser(42L,"existing",null,"ACTIVE",List.of("SERVICE_PROVIDER")); rejectAuthorization();
    }
    @Test void validatesPasswordBeforeConsumingGrantIncludingBcryptByteLimit() {
        for(String invalid:List.of("short","          ","a".repeat(73),"界".repeat(30))) assertThatThrownBy(() -> service.setup(principal,new PhonePasswordSetupRequest("grant",invalid))).isInstanceOf(InvalidFieldsException.class);
        verify(grants,never()).consume(any(),any(),any()); verifyNoInteractions(passwords);
    }
    private void rejectAuthorization() {
        assertThatThrownBy(() -> service.authorize(principal)).isInstanceOf(ApiException.class).extracting("code").isEqualTo("RECENT_PHONE_OTP_REQUIRED"); verifyNoInteractions(passwords);
    }
}
