package com.jobhub.security;

import com.jobhub.entity.auth.User;
import com.jobhub.entity.auth.UserSession;
import com.jobhub.repository.access.UserRoleRepository;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.auth.UserSessionRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** A token carrying a session id stops working as soon as that session is revoked. */
class JwtSessionBindingTest {
    JwtService jwt = new JwtService("0123456789abcdef0123456789abcdef-session-test", 900);
    UserRepository users = mock(UserRepository.class);
    UserRoleRepository roles = mock(UserRoleRepository.class);
    UserSessionRepository sessions = mock(UserSessionRepository.class);
    JwtAuthenticationFilter filter = new JwtAuthenticationFilter(jwt, users, roles, sessions);
    User user;
    UserSession session;

    @BeforeEach
    void setUp() {
        user = new User(); user.setUserId(3L); user.setUsername("nimal"); user.setStatus("ACTIVE");
        when(users.findById(3L)).thenReturn(Optional.of(user));
        when(roles.findActiveRoleNamesByUserId(3L)).thenReturn(List.of("SERVICE_PROVIDER"));
        session = new UserSession(); session.setSessionId(10L); session.setUserId(3L);
        when(sessions.findById(10L)).thenReturn(Optional.of(session));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private AuthenticatedUser authenticate(String token) throws Exception {
        SecurityContextHolder.clearContext();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/me/security");
        request.addHeader("Authorization", "Bearer " + token);
        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth == null ? null : (AuthenticatedUser) auth.getPrincipal();
    }

    @Test
    void sessionIdTravelsInTokenAndRevocationIsImmediate() throws Exception {
        String token = jwt.createAccessToken(user, List.of("SERVICE_PROVIDER"), 10L);
        assertThat(jwt.extractSessionId(token)).isEqualTo(10L);
        assertThat(authenticate(token).sessionId()).isEqualTo(10L);

        session.setRevokedAt(LocalDateTime.now());
        assertThat(authenticate(token)).isNull();
    }

    @Test
    void sessionOfAnotherUserOrMissingSessionIsRejected() throws Exception {
        session.setUserId(4L);
        assertThat(authenticate(jwt.createAccessToken(user, List.of("SERVICE_PROVIDER"), 10L))).isNull();
        assertThat(authenticate(jwt.createAccessToken(user, List.of("SERVICE_PROVIDER"), 99L))).isNull();
    }

    @Test
    void legacyTokenWithoutSessionStillWorks() throws Exception {
        AuthenticatedUser principal = authenticate(jwt.createAccessToken(user, List.of("SERVICE_PROVIDER")));
        assertThat(principal).isNotNull();
        assertThat(principal.sessionId()).isNull();
        verify(sessions, never()).findById(any());
    }

    @Test
    void newProviderCannotBypassOnboardingButCanResumeIt() throws Exception {
        user.setProviderOnboardingRequired(true);
        assertPath("/api/v1/providers/me/services",403);
        assertPath("/api/v1/providers/me/auth-onboarding",200);
        assertPath("/api/v1/markets",200);
        assertPath("/api/v1/me/password/setup/authorize",200);
        assertPath("/api/v1/providers/me/profile",403);
        user.setPhoneVerified(true); user.setPasswordHash("configured");
        assertPath("/api/v1/providers/me/profile",200);
        assertPath("/api/v1/providers/me/services",403);
        user.setProviderOnboardingRequired(false);
        assertPath("/api/v1/providers/me/services",200);
    }

    @Test
    void legacyProviderAndCustomerAreExemptFromNewOnboardingGate() throws Exception {
        assertPath("/api/v1/providers/me/services",200);
        user.setProviderOnboardingRequired(true);
        when(roles.findActiveRoleNamesByUserId(3L)).thenReturn(List.of("CUSTOMER"));
        assertPath("/api/v1/customers/me/profile",200);
    }

    private void assertPath(String path,int status) throws Exception {
        SecurityContextHolder.clearContext();
        var request=new MockHttpServletRequest("GET",path);
        request.addHeader("Authorization","Bearer "+jwt.createAccessToken(user,List.of("SERVICE_PROVIDER"),10L));
        var response=new MockHttpServletResponse(); var chain=new MockFilterChain();
        filter.doFilter(request,response,chain);
        assertThat(response.getStatus()).isEqualTo(status);
        if(status==403) {
            assertThat(chain.getRequest()).isNull();
            assertThat(response.getContentAsString()).contains("PROVIDER_ONBOARDING_REQUIRED");
        } else assertThat(chain.getRequest()).isNotNull();
    }
}
