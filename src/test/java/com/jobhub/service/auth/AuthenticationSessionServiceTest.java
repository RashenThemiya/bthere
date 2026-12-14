package com.jobhub.service.auth;

import com.jobhub.dto.auth.LoginResponse;
import com.jobhub.dto.auth.RefreshTokenRequest;
import com.jobhub.dto.auth.LoginRequest;
import com.jobhub.dto.auth.OtpVerifyRequest;
import com.jobhub.dto.auth.RegistrationType;
import com.jobhub.entity.auth.VerificationToken;
import com.jobhub.entity.access.Role;
import com.jobhub.exception.UnauthorizedException;
import com.jobhub.entity.auth.User;
import com.jobhub.entity.auth.UserSession;
import com.jobhub.repository.access.RoleRepository;
import com.jobhub.repository.access.UserRoleRepository;
import com.jobhub.repository.auth.UserAuthProviderRepository;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.auth.UserSessionRepository;
import com.jobhub.repository.auth.VerificationTokenRepository;
import com.jobhub.security.GoogleIdTokenVerifier;
import com.jobhub.security.JwtService;
import com.jobhub.security.OtpHashService;
import com.jobhub.security.RefreshTokenService;
import com.jobhub.service.provider.ProviderMarketLookupService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@ExtendWith(MockitoExtension.class)
class AuthenticationSessionServiceTest {

    @Mock private UserRepository userRepository;
    @Mock private UserAuthProviderRepository authProviderRepository;
    @Mock private RoleRepository roleRepository;
    @Mock private UserRoleRepository userRoleRepository;
    @Mock private UserSessionRepository userSessionRepository;
    @Mock private VerificationTokenRepository verificationTokenRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private JwtService jwtService;
    @Mock private GoogleIdTokenVerifier googleIdTokenVerifier;
    @Mock private RefreshTokenService refreshTokenService;
    @Mock private OtpHashService otpHashService;
    @Mock private TextLkSmsService smsService;
    @Mock private AwsSesEmailService emailService;
    @Mock private ProviderMarketLookupService providerMarketLookupService;
    @Mock private HttpServletRequest httpRequest;
    @Mock private AuthenticationLimits limits;
    @Mock private PhoneAuthenticationPolicy phonePolicy;

    @InjectMocks
    private AuthenticationService authenticationService;

    @Test
    void refreshRotatesRefreshTokenAndReturnsNewAccessToken() {
        ReflectionTestUtils.setField(authenticationService, "refreshTokenDays", 30L);

        User user = new User();
        user.setUserId(4L);
        user.setUsername("customer");
        user.setEmail("customer@example.com");
        user.setStatus("ACTIVE");

        UserSession session = new UserSession();
        session.setSessionId(20L);
        session.setUserId(4L);
        session.setRefreshTokenHash("old-hash");
        session.setExpiresAt(LocalDateTime.now().plusDays(2));

        when(refreshTokenService.hash("old-token")).thenReturn("old-hash");
        when(userSessionRepository.findByRefreshTokenHash("old-hash"))
                .thenReturn(Optional.of(session));
        when(userRepository.findById(4L)).thenReturn(Optional.of(user));
        when(refreshTokenService.generateToken()).thenReturn("new-token");
        when(refreshTokenService.hash("new-token")).thenReturn("new-hash");
        when(userRoleRepository.findActiveRoleNamesByUserId(4L))
                .thenReturn(List.of("CUSTOMER"));
        when(jwtService.createAccessToken(user, List.of("CUSTOMER"), 20L))
                .thenReturn("new-access-token");
        when(jwtService.getAccessTokenSeconds()).thenReturn(900L);
        when(httpRequest.getRemoteAddr()).thenReturn("127.0.0.1");
        when(httpRequest.getHeader("User-Agent")).thenReturn("test-client");

        LoginResponse response = authenticationService.refresh(
                new RefreshTokenRequest("old-token"),
                httpRequest
        );

        assertThat(response.accessToken()).isEqualTo("new-access-token");
        assertThat(response.refreshToken()).isEqualTo("new-token");
        assertThat(session.getRefreshTokenHash()).isEqualTo("new-hash");
        assertThat(session.getLastUsedAt()).isNotNull();
        verify(userSessionRepository).save(session);
    }

    @Test
    void logoutAllRevokesEveryActiveSession() {
        UserSession first = new UserSession();
        UserSession second = new UserSession();
        when(userSessionRepository.findAllByUserIdAndRevokedAtIsNull(4L))
                .thenReturn(List.of(first, second));

        authenticationService.logoutAll(4L);

        assertThat(first.getRevokedAt()).isNotNull();
        assertThat(second.getRevokedAt()).isNotNull();
        verify(userSessionRepository).saveAll(List.of(first, second));
    }

    private User phoneUser() {
        var user = new User(); user.setUserId(4L); user.setUsername("existing-provider");
        user.setPhoneNumber("+94771234567"); user.setPhoneVerified(true);
        user.setPasswordHash("password-hash"); user.setStatus("ACTIVE"); return user;
    }

    private void tokens() {
        ReflectionTestUtils.setField(authenticationService, "refreshTokenDays", 30L);
        when(refreshTokenService.generateToken()).thenReturn("refresh");
        when(refreshTokenService.hash("refresh")).thenReturn("refresh-hash");
        when(userSessionRepository.save(any())).thenAnswer(call -> {
            UserSession session = call.getArgument(0); session.setSessionId(20L); return session;
        });
        when(userRoleRepository.findActiveRoleNamesByUserId(4L)).thenReturn(List.of("SERVICE_PROVIDER"));
    }

    @Test void phoneAndPasswordLogsInSameAccountWithoutSendingAnOtp() {
        var user=phoneUser(); loginIdentity(user,user.getPhoneNumber());
        when(passwordEncoder.matches("correct-password",user.getPasswordHash())).thenReturn(true); tokens();
        var response=authenticationService.login(new LoginRequest("  +94771234567  ","correct-password"),httpRequest);
        assertThat(response.user().id()).isEqualTo(4L);
        assertThat(response.user().username()).isEqualTo("existing-provider");
        verifyNoInteractions(smsService,verificationTokenRepository);
        var session=org.mockito.ArgumentCaptor.forClass(UserSession.class);
        verify(userSessionRepository).save(session.capture());
        assertThat(session.getValue().getPhoneOtpVerifiedAt()).isNull();
        assertThat(session.getValue().getPhoneOtpVerifiedNumber()).isNull();
    }

    @Test void rejectsUnverifiedPhoneUnknownPhoneAndNationalFormat() {
        var user=phoneUser(); user.setPhoneVerified(false);
        loginIdentity(user,user.getPhoneNumber());
        for(String identifier:List.of("+94771234567","+94770000000","0771234567"))
            assertThatThrownBy(() -> authenticationService.login(new LoginRequest(identifier,"password"),httpRequest))
                    .isInstanceOf(UnauthorizedException.class).hasMessage("Invalid username or password");
        verifyNoInteractions(smsService,userSessionRepository);
    }

    @Test void rejectsWrongPasswordPasswordlessAndInactivePhoneAccounts() {
        var user=phoneUser(); loginIdentity(user,user.getPhoneNumber());
        assertThatThrownBy(() -> authenticationService.login(new LoginRequest(user.getPhoneNumber(),"wrong"),httpRequest)).isInstanceOf(UnauthorizedException.class);
        user.setPasswordHash(null);
        assertThatThrownBy(() -> authenticationService.login(new LoginRequest(user.getPhoneNumber(),"wrong"),httpRequest)).isInstanceOf(UnauthorizedException.class);
        user.setStatus("SUSPENDED");
        assertThatThrownBy(() -> authenticationService.login(new LoginRequest(user.getPhoneNumber(),"wrong"),httpRequest)).isInstanceOf(UnauthorizedException.class);
        verifyNoInteractions(userSessionRepository,smsService);
    }

    @Test void oversizedPasswordIsAGenericCredentialFailureWithoutCallingBcrypt() {
        var user=phoneUser(); loginIdentity(user,"provider@example.test");
        assertThatThrownBy(() -> authenticationService.login(new LoginRequest("provider@example.test","x".repeat(73)),httpRequest))
                .isInstanceOf(UnauthorizedException.class).extracting("code").isEqualTo("INVALID_CREDENTIALS");
        verifyNoInteractions(passwordEncoder,userSessionRepository,smsService);
    }

    @Test void existingEmailPasswordLoginStillWorksAndDoesNotGrantPhoneProof() {
        var user=phoneUser(); loginIdentity(user,"provider@example.test");
        when(passwordEncoder.matches("correct-password",user.getPasswordHash())).thenReturn(true); tokens();
        assertThat(authenticationService.login(new LoginRequest("Provider@Example.Test","correct-password"),httpRequest).user().id()).isEqualTo(4L);
        verify(userRepository,never()).findByPhoneNumber(anyString());
        var capture=org.mockito.ArgumentCaptor.forClass(UserSession.class); verify(userSessionRepository).save(capture.capture());
        assertThat(capture.getValue().getPhoneOtpVerifiedAt()).isNull();
    }

    private void loginIdentity(User user,String identifier) {
        when(userRepository.findLoginIdentityIds(identifier)).thenReturn(List.of(user.getUserId()));
        when(userRepository.lockById(user.getUserId())).thenReturn(Optional.of(user));
    }

    @Test void phoneOtpLoginStillWorksForPasswordlessAccountsAndGrantsFreshSessionProof() {
        var user=phoneUser(); user.setPasswordHash(null);
        when(userRepository.findByPhoneNumber(user.getPhoneNumber())).thenReturn(Optional.of(user));
        var token=new VerificationToken(); token.setAttemptCount(0); token.setExpiresAt(LocalDateTime.now().plusMinutes(5)); token.setTokenHash("otp-hash");
        ReflectionTestUtils.setField(authenticationService,"otpMaxAttempts",5);
        when(verificationTokenRepository.findFirstByTypeAndDestinationAndUsedAtIsNullOrderByCreatedAtDesc("PHONE_LOGIN_OTP_PROVIDER",user.getPhoneNumber())).thenReturn(Optional.of(token));
        when(otpHashService.matches("otp-hash","PHONE_LOGIN_OTP_PROVIDER",user.getPhoneNumber(),"123456")).thenReturn(true);
        when(authProviderRepository.existsByProviderAndProviderUserId("PHONE",user.getPhoneNumber())).thenReturn(true); tokens();
        var response=authenticationService.verifyOtp(new OtpVerifyRequest(user.getPhoneNumber(),"123456",RegistrationType.SERVICE_PROVIDER),httpRequest);
        assertThat(response.user().id()).isEqualTo(user.getUserId());
        assertThat(user.getPasswordHash()).isNull(); assertThat(token.getUsedAt()).isNotNull();
        var capture=org.mockito.ArgumentCaptor.forClass(UserSession.class); verify(userSessionRepository).save(capture.capture());
        assertThat(capture.getValue().getPhoneOtpVerifiedAt()).isNotNull();
        assertThat(capture.getValue().getPhoneOtpVerifiedNumber()).isEqualTo(user.getPhoneNumber());
        verifyNoInteractions(passwordEncoder);
    }

    @Test void phoneOtpRegistrationCreatesTheSamePasswordlessFlowWithSetupProof() {
        String phone="+94771234567";
        var token=new VerificationToken(); token.setAttemptCount(0); token.setExpiresAt(LocalDateTime.now().plusMinutes(5)); token.setTokenHash("otp-hash");
        ReflectionTestUtils.setField(authenticationService,"otpMaxAttempts",5);
        when(verificationTokenRepository.findFirstByTypeAndDestinationAndUsedAtIsNullOrderByCreatedAtDesc("PHONE_REGISTER_OTP_PROVIDER",phone)).thenReturn(Optional.of(token));
        when(otpHashService.matches("otp-hash","PHONE_REGISTER_OTP_PROVIDER",phone,"123456")).thenReturn(true);
        when(userRepository.saveAndFlush(any())).thenAnswer(call -> { User user=call.getArgument(0); user.setUserId(4L); return user; });
        var role=new Role(); role.setRoleId(1L); when(roleRepository.findByName("SERVICE_PROVIDER")).thenReturn(Optional.of(role));
        tokens();
        var response=authenticationService.verifyOtp(new OtpVerifyRequest(phone,"123456",RegistrationType.SERVICE_PROVIDER),httpRequest);
        assertThat(response.user().id()).isEqualTo(4L); assertThat(response.user().email()).isNull();
        var capture=org.mockito.ArgumentCaptor.forClass(UserSession.class); verify(userSessionRepository).save(capture.capture());
        assertThat(capture.getValue().getPhoneOtpVerifiedNumber()).isEqualTo(phone);
    }

    @Test void refreshDoesNotExtendPhoneOtpProof() {
        var user=phoneUser(); var session=new UserSession(); session.setSessionId(20L); session.setUserId(4L);
        session.setPhoneOtpVerifiedNumber(user.getPhoneNumber()); var proof=LocalDateTime.now().minusMinutes(10);
        session.setPhoneOtpVerifiedAt(proof); session.setExpiresAt(LocalDateTime.now().plusDays(1));
        ReflectionTestUtils.setField(authenticationService,"refreshTokenDays",30L);
        when(refreshTokenService.hash("old-token")).thenReturn("old-hash");
        when(userSessionRepository.findByRefreshTokenHash("old-hash")).thenReturn(Optional.of(session));
        when(userRepository.findById(4L)).thenReturn(Optional.of(user));
        when(refreshTokenService.generateToken()).thenReturn("new-token"); when(refreshTokenService.hash("new-token")).thenReturn("new-hash");
        authenticationService.refresh(new RefreshTokenRequest("old-token"),httpRequest);
        assertThat(session.getPhoneOtpVerifiedAt()).isEqualTo(proof);
    }
}
