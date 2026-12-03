package com.jobhub.service.engagement;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobhub.config.NotificationWebSocketConfig;
import com.jobhub.config.SecurityConfig;
import com.jobhub.dto.engagement.NotificationApi.NotificationView;
import com.jobhub.dto.engagement.NotificationApi.UnreadCount;
import com.jobhub.entity.auth.User;
import com.jobhub.repository.access.UserRoleRepository;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.engagement.NotificationRepository;
import com.jobhub.security.JwtAuthenticationFilter;
import com.jobhub.security.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.socket.*;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/** Real Tomcat + real WebSocket client; only the database is mocked. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        classes = NotificationWebSocketIntegrationTest.App.class,
        properties = {
                "app.security.jwt.secret=test-only-jwt-secret-with-at-least-32-characters",
                "app.security.jwt.access-token-seconds=3",
                "notifications.ws.ping-ms=3600000"
        })
class NotificationWebSocketIntegrationTest {

    @Configuration
    @EnableAutoConfiguration(exclude = {DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class,
            JpaRepositoriesAutoConfiguration.class})
    @Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtService.class, NotificationWebSocketConfig.class,
            NotificationSocketHandler.class, NotificationSockets.class, NotificationSocketPublisher.class,
            LocalNotificationFanout.class})
    static class App {}

    @LocalServerPort int port;
    @Autowired JwtService jwt;
    @Autowired NotificationSockets sockets;
    @Autowired NotificationSocketPublisher publisher;
    @Autowired ObjectMapper mapper;
    @MockitoBean UserRepository users;
    @MockitoBean UserRoleRepository roles;
    @MockitoBean com.jobhub.repository.auth.UserSessionRepository sessions;
    @MockitoBean NotificationRepository notifications;
    @MockitoBean NotificationService service;

    private String token(long userId, String role) {
        var user = new User();
        user.setUserId(userId); user.setUsername("u" + userId); user.setStatus("ACTIVE");
        when(users.findById(userId)).thenReturn(Optional.of(user));
        when(roles.findActiveRoleNamesByUserId(userId)).thenReturn(List.of(role));
        return jwt.createAccessToken(user, List.of(role));
    }

    /** Collects text frames and the close status. */
    static class Client extends TextWebSocketHandler {
        final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        final CompletableFuture<CloseStatus> closed = new CompletableFuture<>();
        @Override protected void handleTextMessage(WebSocketSession s, TextMessage m) { messages.add(m.getPayload()); }
        @Override public void afterConnectionClosed(WebSocketSession s, CloseStatus status) { closed.complete(status); }
        JsonNode next(ObjectMapper mapper) throws Exception {
            String m = messages.poll(5, TimeUnit.SECONDS);
            assertThat(m).as("message within 5s").isNotNull();
            return mapper.readTree(m);
        }
    }

    private WebSocketSession connect(Client client, String path, String bearer) throws Exception {
        var headers = new WebSocketHttpHeaders();
        if (bearer != null) headers.setBearerAuth(bearer);
        return new StandardWebSocketClient().execute(client, headers, URI.create("ws://localhost:" + port + path))
                .get(5, TimeUnit.SECONDS);
    }

    @Test
    void customerSocketGetsUnreadCountThenLiveNotificationsAndPong() throws Exception {
        String token = token(501L, "CUSTOMER");
        when(service.unreadCount(501L, "CUSTOMER")).thenReturn(new UnreadCount(2));
        when(notifications.countUnread(501L, "CUSTOMER")).thenReturn(3L);
        var client = new Client();
        var session = connect(client, "/ws/customers/me/notifications", token);

        var hello = client.next(mapper);
        assertThat(hello.path("type").asText()).isEqualTo("UNREAD_COUNT");
        assertThat(hello.path("unreadCount").asLong()).isEqualTo(2);

        var view = new NotificationView(77L, "BOOKING_CONFIRMED", "Booking confirmed", "Your booking is confirmed.",
                5L, 9L, false, null, Instant.parse("2026-11-30T10:00:00Z"));
        publisher.created(new NotificationEvents.Created(501L, "CUSTOMER", view));
        // Another inbox's notification must not arrive on this socket.
        publisher.created(new NotificationEvents.Created(501L, "PROVIDER", view));
        publisher.created(new NotificationEvents.Created(999L, "CUSTOMER", view));

        var live = client.next(mapper);
        assertThat(live.path("type").asText()).isEqualTo("NOTIFICATION");
        assertThat(live.path("unreadCount").asLong()).isEqualTo(3);
        assertThat(live.path("notification").path("notificationId").asLong()).isEqualTo(77);
        assertThat(live.path("notification").path("createdAt").asText()).isEqualTo("2026-11-30T10:00:00Z");

        session.sendMessage(new TextMessage("{\"type\":\"PING\"}"));
        assertThat(client.next(mapper).path("type").asText()).isEqualTo("PONG");
        assertThat(client.messages.poll(300, TimeUnit.MILLISECONDS)).isNull();
        session.close();
    }

    @Test
    void providerSocketWithQueryTokenGetsBadgeUpdates() throws Exception {
        String token = token(502L, "SERVICE_PROVIDER");
        when(service.unreadCount(502L, "PROVIDER")).thenReturn(new UnreadCount(4));
        when(notifications.countUnread(502L, "PROVIDER")).thenReturn(0L);
        var client = new Client();
        var session = new StandardWebSocketClient().execute(client, null,
                URI.create("ws://localhost:" + port + "/ws/providers/me/notifications?access_token=" + token)).get(5, TimeUnit.SECONDS);
        assertThat(client.next(mapper).path("unreadCount").asLong()).isEqualTo(4);

        publisher.unreadChanged(new NotificationEvents.UnreadChanged(502L, "PROVIDER"));
        var badge = client.next(mapper);
        assertThat(badge.path("type").asText()).isEqualTo("UNREAD_COUNT");
        assertThat(badge.path("unreadCount").asLong()).isEqualTo(0);
        session.close();
    }

    @Test
    void handshakeIsRejectedWithoutTokenOrWithWrongRole() throws Exception {
        String provider = token(503L, "SERVICE_PROVIDER");
        assertThatThrownBy(() -> connect(new Client(), "/ws/customers/me/notifications", null))
                .hasStackTraceContaining("401");
        assertThatThrownBy(() -> connect(new Client(), "/ws/customers/me/notifications", provider))
                .hasStackTraceContaining("403");
    }

    @Test
    void socketIsClosedWith4401WhenTheTokenExpires() throws Exception {
        String token = token(504L, "CUSTOMER");
        when(service.unreadCount(504L, "CUSTOMER")).thenReturn(new UnreadCount(0));
        var client = new Client();
        connect(client, "/ws/customers/me/notifications", token);
        client.next(mapper);
        assertThat(sockets.count(504L, "CUSTOMER")).isEqualTo(1);

        sockets.heartbeat();   // token (3 s) still valid: just a ping
        assertThat(client.closed).isNotDone();
        Thread.sleep(3_200);
        sockets.heartbeat();
        assertThat(client.closed.get(5, TimeUnit.SECONDS).getCode()).isEqualTo(4401);
        assertThat(sockets.count(504L, "CUSTOMER")).isZero();
    }
}
