package com.jobhub.service.auth;

import com.jobhub.dto.auth.*;
import com.jobhub.dto.auth.PhoneCredentialsApi.*;
import com.jobhub.dto.provider.ProviderProfileRequest;
import com.jobhub.entity.auth.*;
import com.jobhub.entity.access.Role;
import com.jobhub.entity.market.Market;
import com.jobhub.exception.*;
import com.jobhub.repository.auth.*;
import com.jobhub.repository.access.*;
import com.jobhub.repository.provider.ServiceProviderRepository;
import com.jobhub.repository.market.MarketRepository;
import com.jobhub.security.*;
import com.jobhub.service.provider.*;
import com.jobhub.controller.provider.ProviderAuthenticationOnboardingController;
import com.jobhub.service.upload.ProfilePhotoUrls;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.crypto.password.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@DataJpaTest(properties={"spring.flyway.enabled=false","spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.datasource.url=jdbc:h2:mem:phoneauth;MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver","spring.datasource.username=sa","spring.datasource.password=",
        "spring.datasource.hikari.maximum-pool-size=10","app.security.otp.expiry-seconds=300","app.security.otp.resend-seconds=60","app.security.otp.max-attempts=5",
        "app.security.refresh-token-days=30","logging.level.org.hibernate.SQL=OFF","logging.level.org.hibernate.orm.jdbc.bind=OFF"},showSql=false)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation=Propagation.NOT_SUPPORTED)
@Import({PhoneAuthenticationIntegrationTest.Config.class,AuthenticationService.class,AuthenticationLimits.class,
        PhoneAuthenticationPolicy.class,PhoneCredentialAuthorizations.class,PhonePasswordSetupService.class,
        PhonePasswordRecoveryService.class,ProviderProfileService.class,ProviderMarketLookupService.class,
        ProviderAuthenticationOnboardingController.class})
class PhoneAuthenticationIntegrationTest {
    @TestConfiguration static class Config {
        @Bean PasswordEncoder encoder() { return new BCryptPasswordEncoder(4); }
        @Bean RefreshTokenService secrets() { return new RefreshTokenService(); }
        @Bean OtpHashService hashes() { return new OtpHashService("test-only-otp-hash-secret-at-least-32-bytes"); }
        @Bean ProfilePhotoUrls photos() { return new ProfilePhotoUrls("test","eu-north-1","","https://api.test"); }
    }
    @MockitoBean TextLkSmsService sms;
    @MockitoBean AwsSesEmailService email;
    @MockitoBean JwtService jwt;
    @MockitoBean GoogleIdTokenVerifier google;
    @MockitoBean ProviderServiceApprovalService approvals;
    @Autowired AuthenticationService auth;
    @Autowired PhonePasswordSetupService setup;
    @Autowired PhonePasswordRecoveryService recovery;
    @Autowired ProviderProfileService profiles;
    @Autowired ProviderAuthenticationOnboardingController onboarding;
    @Autowired UserRepository users;
    @Autowired UserSessionRepository sessions;
    @Autowired VerificationTokenRepository tokens;
    @Autowired RoleRepository roles;
    @Autowired UserRoleRepository userRoles;
    @Autowired ServiceProviderRepository providers;
    @Autowired MarketRepository markets;
    @Autowired AuthenticationLimits limits;
    @Autowired PasswordEncoder passwords;
    @Autowired JdbcTemplate jdbc;
    String phone,ip;
    MockHttpServletRequest http;
    @BeforeEach void fixture() {
        phone="+9477"+String.format("%07d",new Random().nextInt(10_000_000)); ip=UUID.randomUUID().toString();
        http=new MockHttpServletRequest(); http.setRemoteAddr(ip);
        when(jwt.getAccessTokenSeconds()).thenReturn(900L);
        if(roles.findByName("SERVICE_PROVIDER").isEmpty()) { var role=new Role(); role.setName("SERVICE_PROVIDER"); role.setStatus("ACTIVE"); roles.saveAndFlush(role); }
        if(roles.findByName("CUSTOMER").isEmpty()) { var role=new Role(); role.setName("CUSTOMER"); role.setStatus("ACTIVE"); roles.saveAndFlush(role); }
    }
    String code() {
        var captured=org.mockito.ArgumentCaptor.forClass(String.class); verify(sms,atLeastOnce()).sendOtp(eq(phone),captured.capture(),eq(300L)); return captured.getValue();
    }
    LoginResponse signup() {
        auth.requestOtp(new OtpRequest(phone,RegistrationType.SERVICE_PROVIDER),ip);
        return auth.verifyOtp(new OtpVerifyRequest(phone,code(),RegistrationType.SERVICE_PROVIDER),http);
    }
    AuthenticatedUser principal(Long id) {
        var session=sessions.findAllByUserIdAndRevokedAtIsNull(id).stream().max(Comparator.comparing(UserSession::getSessionId)).orElseThrow();
        return new AuthenticatedUser(id,"user",null,"ACTIVE",userRoles.findActiveRoleNamesByUserId(id),session.getSessionId());
    }
    Long configuredAccount() {
        var login=signup(); var user=principal(login.user().id()); var grant=setup.authorize(user);
        setup.setup(user,new PhonePasswordSetupRequest(grant.authorizationToken(),"ExamplePassword123!")); return user.id();
    }
    @Test void registrationPasswordLoginAndProfileFormCompleteOneAccountWithoutEmail() {
        var login=signup(); Long id=login.user().id(); var user=principal(id);
        assertThat(login.user().email()).isNull(); assertThat(onboarding.get(user).nextStep()).isEqualTo("SET_PASSWORD");
        var grant=setup.authorize(user); setup.setup(user,new PhonePasswordSetupRequest(grant.authorizationToken(),"ExamplePassword123!"));
        assertThat(onboarding.get(user).nextStep()).isEqualTo("COMPLETE_PROFILE");
        assertThat(auth.login(new LoginRequest(phone,"ExamplePassword123!"),http).user().id()).isEqualTo(id);
        var market=new Market(); market.setName("Test "+ip); market.setCountryCode(UUID.randomUUID().toString()); market.setStatus("ACTIVE"); market=markets.saveAndFlush(market);
        var input=new ProviderProfileRequest("Example","Provider",null,null,LocalDate.of(1990,1,1),"MALE",null,null,"AVAILABLE",market.getMarketId());
        var profile=profiles.upsert(id,input); var retry=profiles.upsert(id,input);
        assertThat(profile.availabilityStatus()).isEqualTo("OFFLINE"); assertThat(retry.serviceProviderId()).isEqualTo(profile.serviceProviderId());
        assertThat(onboarding.get(user).nextStep()).isEqualTo("READY"); assertThat(onboarding.get(user).profileCompleted()).isTrue();
        assertThat(users.findById(id).orElseThrow().isProviderOnboardingRequired()).isFalse();
    }
    @Test void profileCannotBypassRequiredPasswordSetup() {
        var login=signup(); var input=new ProviderProfileRequest("First","Last",null,null,LocalDate.of(1990,1,1),"OTHER",null,null,"OFFLINE",1L);
        assertThatThrownBy(() -> profiles.upsert(login.user().id(),input)).isInstanceOf(ApiException.class).extracting("code").isEqualTo("PASSWORD_SETUP_REQUIRED");
        assertThat(providers.findByUserId(login.user().id())).isEmpty();
    }
    @Test void setupProofAndGrantAreSingleUseAndOrdinarySessionIsInsufficient() {
        var login=signup(); var principal=principal(login.user().id()); var grant=setup.authorize(principal);
        assertThatThrownBy(() -> setup.authorize(principal)).isInstanceOf(ApiException.class);
        setup.setup(principal,new PhonePasswordSetupRequest(grant.authorizationToken(),"ExamplePassword123!"));
        assertThatThrownBy(() -> setup.setup(principal,new PhonePasswordSetupRequest(grant.authorizationToken(),"OtherPassword123!")))
                .isInstanceOf(UnauthorizedException.class);
        assertThat(passwords.matches("ExamplePassword123!",users.findById(principal.id()).orElseThrow().getPasswordHash())).isTrue();
    }
    @Test void recoveryResetsPasswordRevokesAllSessionsAndDoesNotLogIn() {
        Long id=configuredAccount(); recovery.request(new Phone(phone),ip); var grant=recovery.verify(new Verify(phone,code()),ip);
        var response=recovery.reset(new Reset(grant.authorizationToken(),"NewPassword456!")); assertThat(response.sessionsRevoked()).isGreaterThanOrEqualTo(1);
        assertThat(sessions.findAllByUserIdAndRevokedAtIsNull(id)).isEmpty();
        assertThatThrownBy(() -> auth.login(new LoginRequest(phone,"ExamplePassword123!"),http)).isInstanceOf(UnauthorizedException.class);
        assertThat(auth.login(new LoginRequest(phone,"NewPassword456!"),http).user().id()).isEqualTo(id);
        assertThatThrownBy(() -> recovery.reset(new Reset(grant.authorizationToken(),"AnotherPassword456!"))).isInstanceOf(UnauthorizedException.class);
    }
    @Test void recoveryNeverCreatesUnknownAccounts() {
        var result=recovery.request(new Phone(phone),ip); assertThat(result.expiresIn()).isEqualTo(300);
        verifyNoInteractions(sms); assertThat(users.findByPhoneNumber(phone)).isEmpty();
        assertThatThrownBy(() -> recovery.verify(new Verify(phone,"000000"),ip)).isInstanceOf(UnauthorizedException.class);
        assertThat(users.findByPhoneNumber(phone)).isEmpty();
    }
    @Test void recoveryAndSetupAuthorizationsCannotBeUsedAcrossPurposesOrAccounts() {
        Long id=configuredAccount(); recovery.request(new Phone(phone),ip); var grant=recovery.verify(new Verify(phone,code()),ip);
        assertThatThrownBy(() -> setup.setup(principal(id),new PhonePasswordSetupRequest(grant.authorizationToken(),"NewPassword456!"))).isInstanceOf(UnauthorizedException.class);
        recovery.reset(new Reset(grant.authorizationToken(),"NewPassword456!"));
    }
    @Test void invalidOtpAttemptsPersistAndExhaustionCannotBeReplayed() {
        Long id=configuredAccount(); recovery.request(new Phone(phone),ip); String correct=code(); String wrong=correct.equals("000000")?"111111":"000000";
        for(int i=0;i<5;i++) assertThatThrownBy(() -> recovery.verify(new Verify(phone,wrong),ip)).isInstanceOf(UnauthorizedException.class);
        assertThatThrownBy(() -> recovery.verify(new Verify(phone,correct),ip)).isInstanceOf(UnauthorizedException.class);
        assertThat(users.findById(id).orElseThrow().getPasswordChangedAt()).isNotNull();
    }
    @Test void supersededRecoveryCodesAndExpiredAuthorizationsAreRejected() {
        configuredAccount(); recovery.request(new Phone(phone),ip); String old=code();
        jdbc.update("UPDATE verification_token SET created_at=? WHERE type=? AND destination=?",java.sql.Timestamp.valueOf(LocalDateTime.now().minusMinutes(2)),PhonePasswordRecoveryService.PURPOSE,phone);
        recovery.request(new Phone(phone),ip); String current=code();
        if(!current.equals(old)) assertThatThrownBy(() -> recovery.verify(new Verify(phone,old),ip)).isInstanceOf(UnauthorizedException.class);
        var grant=recovery.verify(new Verify(phone,current),ip);
        jdbc.update("UPDATE verification_token SET expires_at=? WHERE type=? AND destination=?",java.sql.Timestamp.valueOf(LocalDateTime.now().minusSeconds(1)),PhoneCredentialAuthorizations.RESET,phone);
        assertThatThrownBy(() -> recovery.reset(new Reset(grant.authorizationToken(),"NewPassword456!"))).isInstanceOf(UnauthorizedException.class);
    }
    @Test void resendCooldownAndDatabaseLimitsReturnRetryTiming() {
        auth.requestOtp(new OtpRequest(phone,RegistrationType.SERVICE_PROVIDER),ip);
        assertThatThrownBy(() -> auth.requestOtp(new OtpRequest(phone,RegistrationType.SERVICE_PROVIDER),ip)).isInstanceOf(TooManyRequestsException.class);
        limits.reserve("test",ip,1,60);
        assertThatThrownBy(() -> limits.reserve("test",ip,1,60)).isInstanceOf(TooManyRequestsException.class).satisfies(ex -> assertThat(((TooManyRequestsException)ex).getRetryAfterSeconds()).isPositive());
    }
    @Test void replayedRegistrationOtpCannotCreateADuplicateAccountAndResumeUsesLoginOtp() {
        var login=signup(); String first=code();
        assertThatThrownBy(() -> auth.verifyOtp(new OtpVerifyRequest(phone,first,RegistrationType.SERVICE_PROVIDER),http)).isInstanceOf(UnauthorizedException.class);
        auth.requestOtp(new OtpRequest(phone,RegistrationType.SERVICE_PROVIDER),ip);
        var resumed=auth.verifyOtp(new OtpVerifyRequest(phone,code(),RegistrationType.SERVICE_PROVIDER),http);
        assertThat(resumed.user().id()).isEqualTo(login.user().id());
        assertThat(onboarding.get(principal(login.user().id())).nextStep()).isEqualTo("SET_PASSWORD");
    }
    @Test void customerPhoneOtpFlowStillUsesItsExistingContractAndIsNotGated() {
        auth.requestOtp(new OtpRequest(phone,RegistrationType.CUSTOMER),ip);
        var response=auth.verifyOtp(new OtpVerifyRequest(phone,code(),RegistrationType.CUSTOMER),http);
        assertThat(response.user().roles()).contains("CUSTOMER"); assertThat(users.findById(response.user().id()).orElseThrow().isProviderOnboardingRequired()).isFalse();
    }

    @Test void existingCustomerReceivesProviderOtpAndGainsProviderRoleOnSameAccount() {
        auth.requestOtp(new OtpRequest(phone,RegistrationType.CUSTOMER),ip);
        var customer=auth.verifyOtp(new OtpVerifyRequest(phone,code(),RegistrationType.CUSTOMER),http);
        clearInvocations(sms);
        auth.requestOtp(new OtpRequest(phone,RegistrationType.SERVICE_PROVIDER),ip);
        var provider=auth.verifyOtp(new OtpVerifyRequest(phone,code(),RegistrationType.SERVICE_PROVIDER),http);
        assertThat(provider.user().id()).isEqualTo(customer.user().id());
        assertThat(userRoles.findActiveRoleNamesByUserId(customer.user().id())).containsExactly("CUSTOMER","SERVICE_PROVIDER");
        assertThat(users.findById(customer.user().id()).orElseThrow().isProviderOnboardingRequired()).isTrue();
    }

    @Test void existingProviderCanAlsoUseTheCustomerAppWithoutRestartingOnboarding() {
        var registered=signup();
        clearInvocations(sms);
        auth.requestOtp(new OtpRequest(phone,RegistrationType.CUSTOMER),ip);
        var customer=auth.verifyOtp(new OtpVerifyRequest(phone,code(),RegistrationType.CUSTOMER),http);
        assertThat(customer.user().id()).isEqualTo(registered.user().id());
        assertThat(userRoles.findActiveRoleNamesByUserId(customer.user().id())).containsExactly("CUSTOMER","SERVICE_PROVIDER");
    }

    @Test void administrativeAccountsStillReceiveNoProviderOtp() {
        auth.requestOtp(new OtpRequest(phone,RegistrationType.CUSTOMER),ip);
        var signup=auth.verifyOtp(new OtpVerifyRequest(phone,code(),RegistrationType.CUSTOMER),http);
        var admin=roles.findByName("SUPER_ADMIN").orElseGet(() -> { var role=new Role(); role.setName("SUPER_ADMIN"); role.setStatus("ACTIVE"); return roles.saveAndFlush(role); });
        var link=new com.jobhub.entity.access.UserRole(); link.setUserId(signup.user().id()); link.setRoleId(admin.getRoleId()); userRoles.saveAndFlush(link);
        clearInvocations(sms);
        auth.requestOtp(new OtpRequest(phone,RegistrationType.SERVICE_PROVIDER),ip);
        verify(sms,never()).sendOtp(any(),any(),anyLong());
        assertThat(userRoles.findActiveRoleNamesByUserId(signup.user().id())).doesNotContain("SERVICE_PROVIDER");
    }

    @Test void customerCanRegisterSetPasswordLoginAndRecoverWithoutBecomingAProvider() {
        auth.requestOtp(new OtpRequest(phone,RegistrationType.CUSTOMER),ip);
        var signup=auth.verifyOtp(new OtpVerifyRequest(phone,code(),RegistrationType.CUSTOMER),http);
        Long id=signup.user().id(); var customer=principal(id);
        assertThat(signup.user().email()).isNull();
        var initial=setup.authorize(customer);
        setup.setup(customer,new PhonePasswordSetupRequest(initial.authorizationToken(),"CustomerPassword123!"));
        assertThat(auth.login(new LoginRequest(phone,"CustomerPassword123!"),http).user().id()).isEqualTo(id);
        assertThat(recovery.request(new Phone(phone),ip).expiresIn()).isEqualTo(300);
        String recoveryCode=code();
        assertThatThrownBy(() -> auth.verifyOtp(new OtpVerifyRequest(phone,recoveryCode,RegistrationType.CUSTOMER),http))
                .isInstanceOf(UnauthorizedException.class);
        var grant=recovery.verify(new Verify(phone,recoveryCode),ip);
        assertThat(recovery.reset(new Reset(grant.authorizationToken(),"NewCustomerPassword456!")).sessionsRevoked()).isEqualTo(2);
        assertThat(sessions.findAllByUserIdAndRevokedAtIsNull(id)).isEmpty();
        assertThatThrownBy(() -> auth.login(new LoginRequest(phone,"CustomerPassword123!"),http)).isInstanceOf(UnauthorizedException.class);
        var login=auth.login(new LoginRequest(phone,"NewCustomerPassword456!"),http);
        assertThat(login.user().id()).isEqualTo(id); assertThat(login.user().roles()).containsExactly("CUSTOMER");
        assertThat(users.findById(id).orElseThrow().isProviderOnboardingRequired()).isFalse();
        assertThat(providers.findByUserId(id)).isEmpty();
        assertThatThrownBy(() -> recovery.verify(new Verify(phone,recoveryCode),ip)).isInstanceOf(UnauthorizedException.class);
        assertThatThrownBy(() -> recovery.reset(new Reset(grant.authorizationToken(),"AnotherCustomerPassword456!"))).isInstanceOf(UnauthorizedException.class);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"INACTIVE","UNVERIFIED","PASSWORDLESS","ADMIN"})
    void customerRecoveryDoesNotSendCodesToIneligibleAccounts(String reason) {
        auth.requestOtp(new OtpRequest(phone,RegistrationType.CUSTOMER),ip);
        var signup=auth.verifyOtp(new OtpVerifyRequest(phone,code(),RegistrationType.CUSTOMER),http);
        var user=users.findById(signup.user().id()).orElseThrow(); user.setPasswordHash(passwords.encode("CustomerPassword123!"));
        if(reason.equals("INACTIVE")) user.setStatus("INACTIVE");
        if(reason.equals("UNVERIFIED")) user.setPhoneVerified(false);
        if(reason.equals("PASSWORDLESS")) user.setPasswordHash(null);
        if(reason.equals("ADMIN")) {
            var admin=roles.findByName("SUPER_ADMIN").orElseGet(() -> { var role=new Role(); role.setName("SUPER_ADMIN"); role.setStatus("ACTIVE"); return roles.saveAndFlush(role); });
            var link=new com.jobhub.entity.access.UserRole(); link.setUserId(user.getUserId()); link.setRoleId(admin.getRoleId()); userRoles.saveAndFlush(link);
        }
        users.saveAndFlush(user); clearInvocations(sms);
        var accepted=recovery.request(new Phone(phone),ip);
        assertThat(accepted.destination()).isEqualTo(phone); assertThat(accepted.expiresIn()).isEqualTo(300);
        verifyNoInteractions(sms);
        assertThatThrownBy(() -> recovery.verify(new Verify(phone,"000000"),ip)).isInstanceOf(UnauthorizedException.class);
        assertThat(users.findByPhoneNumber(phone).orElseThrow().getUserId()).isEqualTo(user.getUserId());
    }
    @Test void concurrentSetupRequestsConsumeOneAuthorizationAndKeepOnePassword() throws Exception {
        var login=signup(); var user=principal(login.user().id()); var grant=setup.authorize(user); var pool=Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> call=() -> { try { setup.setup(user,new PhonePasswordSetupRequest(grant.authorizationToken(),"ExamplePassword123!")); return true; } catch(RuntimeException rejected) { return false; } };
            var results=pool.invokeAll(List.of(call,call));
            assertThat((results.get(0).get(20,TimeUnit.SECONDS)?1:0)+(results.get(1).get(20,TimeUnit.SECONDS)?1:0)).isEqualTo(1);
        } finally { pool.shutdownNow(); }
    }

    @Test void expiredRegistrationAndRecoveryOtpsAreRejectedWithoutChangingAccounts() {
        auth.requestOtp(new OtpRequest(phone,RegistrationType.SERVICE_PROVIDER),ip); String expired=code();
        jdbc.update("UPDATE verification_token SET expires_at=? WHERE destination=?",java.sql.Timestamp.valueOf(LocalDateTime.now().minusSeconds(1)),phone);
        assertThatThrownBy(() -> auth.verifyOtp(new OtpVerifyRequest(phone,expired,RegistrationType.SERVICE_PROVIDER),http)).isInstanceOf(UnauthorizedException.class);
        assertThat(users.findByPhoneNumber(phone)).isEmpty();
        phone="+9477"+String.format("%07d",new Random().nextInt(10_000_000));
        configuredAccount(); recovery.request(new Phone(phone),ip); String resetCode=code();
        jdbc.update("UPDATE verification_token SET expires_at=? WHERE type=? AND destination=?",java.sql.Timestamp.valueOf(LocalDateTime.now().minusSeconds(1)),PhonePasswordRecoveryService.PURPOSE,phone);
        assertThatThrownBy(() -> recovery.verify(new Verify(phone,resetCode),ip)).isInstanceOf(UnauthorizedException.class);
    }

    @Test void concurrentRegistrationVerificationCreatesExactlyOneUserAndSession() throws Exception {
        auth.requestOtp(new OtpRequest(phone,RegistrationType.SERVICE_PROVIDER),ip); String otp=code();
        var pool=Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> call=() -> { try { auth.verifyOtp(new OtpVerifyRequest(phone,otp,RegistrationType.SERVICE_PROVIDER),http); return true; }
                catch(UnauthorizedException rejected) { return false; } };
            var results=pool.invokeAll(List.of(call,call));
            assertThat((results.get(0).get(20,TimeUnit.SECONDS)?1:0)+(results.get(1).get(20,TimeUnit.SECONDS)?1:0)).isEqualTo(1);
            var user=users.findByPhoneNumber(phone).orElseThrow();
            assertThat(sessions.findAllByUserIdAndRevokedAtIsNull(user.getUserId())).hasSize(1);
        } finally { pool.shutdownNow(); }
    }

    @Test void loginRateLimitCannotBeBypassedBySwitchingFromPhoneToUsername() {
        Long id=configuredAccount(); var user=users.findById(id).orElseThrow();
        for(int i=0;i<20;i++) assertThatThrownBy(() -> auth.login(new LoginRequest(phone,"incorrect-password"),http)).isInstanceOf(UnauthorizedException.class);
        assertThatThrownBy(() -> auth.login(new LoginRequest(user.getUsername(),"ExamplePassword123!"),http))
                .isInstanceOf(TooManyRequestsException.class).extracting("code").isEqualTo("AUTH_RATE_LIMITED");
    }
}
