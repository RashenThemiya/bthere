package com.jobhub.security;

import com.jobhub.entity.auth.User;
import com.jobhub.repository.access.UserRoleRepository;
import com.jobhub.repository.auth.UserRepository;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";
    private static final String WEBSOCKET_PATH_PREFIX = "/ws/";
    /** Request attribute (Instant) set on authenticated WebSocket handshakes: when the access token expires. */
    public static final String TOKEN_EXPIRES_AT_ATTRIBUTE = "jobhub.tokenExpiresAt";

    private final JwtService jwtService;
    private final UserRepository userRepository;
    private final UserRoleRepository userRoleRepository;
    private final com.jobhub.repository.auth.UserSessionRepository userSessionRepository;

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String token = token(request);

        if (token == null) {
            filterChain.doFilter(request, response);
            return;
        }

        try {
            Long userId = jwtService.extractUserId(token);
            Long sessionId = jwtService.extractSessionId(token);
            if (isWebSocket(request)) {
                request.setAttribute(TOKEN_EXPIRES_AT_ATTRIBUTE, jwtService.extractExpiry(token));
            }
            User user = userRepository.findById(userId).orElse(null);

            if (user != null && "ACTIVE".equals(user.getStatus()) && sessionActive(sessionId, userId)) {
                List<String> roles = userRoleRepository.findActiveRoleNamesByUserId(userId);
                List<SimpleGrantedAuthority> authorities = roles.stream()
                        .map(role -> new SimpleGrantedAuthority("ROLE_" + role))
                        .toList();

                AuthenticatedUser principal = new AuthenticatedUser(
                        user.getUserId(),
                        user.getUsername(),
                        user.getEmail(),
                        user.getStatus(),
                        List.copyOf(roles),
                        sessionId
                );

                UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(principal, null, authorities);
                SecurityContextHolder.getContext().setAuthentication(authentication);
                if(user.isProviderOnboardingRequired() && roles.contains("SERVICE_PROVIDER") && !onboardingAllowed(request,user,roles)) {
                    response.setStatus(403); response.setContentType("application/problem+json");
                    response.getWriter().write("{\"type\":\"about:blank\",\"title\":\"Provider onboarding required\",\"status\":403,\"code\":\"PROVIDER_ONBOARDING_REQUIRED\",\"detail\":\"Complete phone verification, password setup and Provider profile before using Provider services\"}");
                    return;
                }
            }
        } catch (JwtException | IllegalArgumentException ignored) {
            SecurityContextHolder.clearContext();
        }

        filterChain.doFilter(request, response);
    }

    private boolean onboardingAllowed(HttpServletRequest request,User user,List<String> roles) {
        String path=request.getRequestURI(),method=request.getMethod();
        // A Customer who is onboarding as a Provider keeps full Customer access; only Provider routes wait for onboarding.
        if(roles.contains("CUSTOMER")
                && !path.startsWith("/api/v1/providers/") && !path.startsWith("/api/v2/providers/")
                && !path.startsWith("/ws/providers/") && !path.startsWith("/api/v1/provider-types/")) return true;
        if(path.startsWith("/api/v1/auth/") || path.equals("/api/v1/providers/me/auth-onboarding")
                || path.startsWith("/api/v1/providers/me/contacts") || path.startsWith("/api/v1/me/")) return true;
        if(path.equals("/api/v1/markets") && method.equals("GET")) return true;
        boolean credentialReady=user.isPhoneVerified() && user.getPasswordHash()!=null;
        if(credentialReady && (path.equals("/api/v1/providers/me/profile") && (method.equals("PUT") || method.equals("GET"))
                || path.equals("/api/v1/uploads/images") && method.equals("POST"))) return true;
        // Public/static reads retain their existing security rules; application actions require completed onboarding.
        return path.startsWith("/api/v1/public/") || path.startsWith("/actuator/");
    }

    /** A token bound to a session is accepted only while that session belongs to the user and is not revoked. */
    private boolean sessionActive(Long sessionId, Long userId) {
        if (sessionId == null) return true;
        return userSessionRepository.findById(sessionId)
                .filter(s -> userId.equals(s.getUserId()) && s.getRevokedAt() == null)
                .isPresent();
    }

    /**
     * The Authorization header, or for WebSocket handshakes only, an {@code access_token} query parameter
     * (browser WebSocket clients cannot set headers).
     */
    private static String token(HttpServletRequest request) {
        String authorization = request.getHeader("Authorization");
        if (authorization != null && authorization.startsWith(BEARER_PREFIX)) {
            return authorization.substring(BEARER_PREFIX.length());
        }
        if (isWebSocket(request)) {
            String query = request.getParameter("access_token");
            if (query != null && !query.isBlank()) return query;
        }
        return null;
    }

    private static boolean isWebSocket(HttpServletRequest request) {
        return request.getRequestURI() != null && request.getRequestURI().startsWith(WEBSOCKET_PATH_PREFIX);
    }
}
