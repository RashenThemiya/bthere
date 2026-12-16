package com.jobhub.config;

import com.jobhub.security.JwtAuthenticationFilter;
import com.jobhub.service.engagement.NotificationService;
import com.jobhub.service.engagement.NotificationSocketHandler;
import com.jobhub.service.engagement.NotificationSockets;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.time.Instant;
import java.util.Map;

/**
 * Live notification sockets:
 * <ul>
 *   <li>{@code /ws/customers/me/notifications} (CUSTOMER)</li>
 *   <li>{@code /ws/providers/me/notifications} (SERVICE_PROVIDER)</li>
 * </ul>
 * Authenticated with the same access token as the REST API (Authorization header, or {@code ?access_token=}).
 */
@Configuration
@EnableWebSocket
@RequiredArgsConstructor
public class NotificationWebSocketConfig implements WebSocketConfigurer {
    public static final String CUSTOMER_PATH = "/ws/customers/me/notifications";
    public static final String PROVIDER_PATH = "/ws/providers/me/notifications";

    private final NotificationSocketHandler handler;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, CUSTOMER_PATH, PROVIDER_PATH)
                .addInterceptors(new InboxHandshake())
                // Auth is a bearer token, never a cookie, so another site cannot ride a user's session:
                // any origin (mobile apps often send none or their own) is safe to accept.
                .setAllowedOriginPatterns("*");
    }

    /** Copies the inbox (from the path) and the token expiry (from the JWT filter) onto the socket session. */
    static class InboxHandshake implements HandshakeInterceptor {
        @Override
        public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                       WebSocketHandler wsHandler, Map<String, Object> attributes) {
            String path = request.getURI().getPath();
            attributes.put(NotificationSockets.AUDIENCE,
                    path.endsWith(CUSTOMER_PATH) ? NotificationService.CUSTOMER : NotificationService.PROVIDER);
            if(request.getPrincipal() instanceof org.springframework.security.core.Authentication auth
                    && auth.getPrincipal() instanceof com.jobhub.security.AuthenticatedUser user && user.sessionId()!=null)
                attributes.put(NotificationSockets.SESSION_ID,user.sessionId());
            if (request instanceof ServletServerHttpRequest servlet
                    && servlet.getServletRequest().getAttribute(JwtAuthenticationFilter.TOKEN_EXPIRES_AT_ATTRIBUTE) instanceof Instant expiry) {
                attributes.put(NotificationSockets.EXPIRES_AT, expiry);
            }
            return true;
        }

        @Override
        public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Exception exception) {
        }
    }
}
