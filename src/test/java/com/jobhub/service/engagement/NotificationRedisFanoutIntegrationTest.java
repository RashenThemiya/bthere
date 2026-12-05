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
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.web.socket.*;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Two real servers sharing one Redis (only the database is mocked). The cross-server test runs when Redis is
 * reachable at REDIS_TEST_HOST:REDIS_TEST_PORT (default localhost:6379) and is skipped otherwise.
 */
class NotificationRedisFanoutIntegrationTest {
    static final String SECRET = "test-only-jwt-secret-with-at-least-32-characters";
    static final String REDIS_HOST = env("REDIS_TEST_HOST", "localhost");
    static final int REDIS_PORT = Integer.parseInt(env("REDIS_TEST_PORT", "6379"));
    final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    @Configuration
    @EnableAutoConfiguration(exclude = {DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class,
            JpaRepositoriesAutoConfiguration.class})
    @Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtService.class, NotificationWebSocketConfig.class,
            NotificationSocketHandler.class, NotificationSockets.class, NotificationSocketPublisher.class,
            LocalNotificationFanout.class, RedisNotificationFanout.class})
    static class App {}

    /** One server process: its own Tomcat, sockets and mocks; Redis and the JWT secret are shared. */
    record Server(ConfigurableApplicationContext context, UserRepository users, UserRoleRepository roles,
                  NotificationRepository notifications, NotificationService service) implements AutoCloseable {
        int port() { return ((ServletWebServerApplicationContext) context).getWebServer().getPort(); }
        NotificationSocketPublisher publisher() { return context.getBean(NotificationSocketPublisher.class); }
        @Override public void close() { context.close(); }
    }

    private static Server start(String redisHost, int redisPort, String channel) {
        var users = mock(UserRepository.class);
        var roles = mock(UserRoleRepository.class);
        var notifications = mock(NotificationRepository.class);
        var service = mock(NotificationService.class);
        // Command-line arguments outrank application.properties (builder .properties() would not).
        String[] args = {"--server.port=0", "--app.security.jwt.secret=" + SECRET, "--app.security.jwt.access-token-seconds=900",
                "--notifications.ws.broadcast=redis", "--notifications.ws.redis-channel=" + channel,
                "--notifications.ws.ping-ms=3600000", "--spring.data.redis.repositories.enabled=false",
                "--spring.data.redis.host=" + redisHost, "--spring.data.redis.port=" + redisPort,
                "--spring.data.redis.ssl.enabled=" + env("REDIS_TEST_SSL", "false"),
                "--spring.data.redis.password=" + env("REDIS_TEST_PASSWORD", ""),
                "--spring.data.redis.timeout=1s", "--spring.data.redis.connect-timeout=1s"};
        var context = new SpringApplicationBuilder(App.class)
                .initializers(ctx -> {
                    var beans = ctx.getBeanFactory();
                    beans.registerSingleton("userRepository", users);
                    beans.registerSingleton("userRoleRepository", roles);
                    beans.registerSingleton("userSessionRepository", mock(com.jobhub.repository.auth.UserSessionRepository.class));
                    beans.registerSingleton("notificationRepository", notifications);
                    beans.registerSingleton("notificationService", service);
                })
                .run(args);
        return new Server(context, users, roles, notifications, service);
    }

    private static String token(Server server, long userId, String role) {
        var user = new User();
        user.setUserId(userId); user.setUsername("u" + userId); user.setStatus("ACTIVE");
        when(server.users().findById(userId)).thenReturn(Optional.of(user));
        when(server.roles().findActiveRoleNamesByUserId(userId)).thenReturn(List.of(role));
        return server.context().getBean(JwtService.class).createAccessToken(user, List.of(role));
    }

    static class Client extends TextWebSocketHandler {
        final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        @Override protected void handleTextMessage(WebSocketSession s, TextMessage m) { messages.add(m.getPayload()); }
    }

    private JsonNode next(Client client) throws Exception {
        String m = client.messages.poll(10, TimeUnit.SECONDS);
        assertThat(m).as("message within 10s").isNotNull();
        return mapper.readTree(m);
    }

    private static WebSocketSession connect(Client client, Server server, String token) throws Exception {
        var headers = new WebSocketHttpHeaders();
        headers.setBearerAuth(token);
        return new StandardWebSocketClient().execute(client, headers,
                URI.create("ws://localhost:" + server.port() + "/ws/customers/me/notifications")).get(5, TimeUnit.SECONDS);
    }

    private static NotificationView view(long id) {
        return new NotificationView(id, "BOOKING_CONFIRMED", "Booking confirmed", "Your booking is confirmed.",
                5L, 9L, false, null, Instant.parse("2026-11-30T10:00:00Z"));
    }

    @Test
    void notificationCreatedOnServerBReachesPhoneConnectedToServerA() throws Exception {
        Assumptions.assumeTrue(reachable(REDIS_HOST, REDIS_PORT), "Redis not reachable; skipping cross-server test");
        String channel = "test:notifications:" + UUID.randomUUID();
        try (var a = start(REDIS_HOST, REDIS_PORT, channel); var b = start(REDIS_HOST, REDIS_PORT, channel)) {
            when(a.service().unreadCount(601L, "CUSTOMER")).thenReturn(new UnreadCount(1));
            when(b.notifications().countUnread(601L, "CUSTOMER")).thenReturn(7L);
            var phone = new Client();
            var session = connect(phone, a, token(a, 601L, "CUSTOMER"));
            assertThat(next(phone).path("type").asText()).isEqualTo("UNREAD_COUNT");
            when(b.service().unreadCount(601L, "CUSTOMER")).thenReturn(new UnreadCount(1));
            var localPhone = new Client();
            var localSession = connect(localPhone, b, token(b, 601L, "CUSTOMER"));
            assertThat(next(localPhone).path("type").asText()).isEqualTo("UNREAD_COUNT");
            awaitSubscribed(a);
            awaitSubscribed(b);

            b.publisher().created(new NotificationEvents.Created(999L, "CUSTOMER", view(1)));   // someone else
            b.publisher().created(new NotificationEvents.Created(601L, "PROVIDER", view(2)));   // other inbox
            b.publisher().created(new NotificationEvents.Created(601L, "CUSTOMER", view(3)));

            var live = next(phone);
            assertThat(live.path("type").asText()).isEqualTo("NOTIFICATION");
            assertThat(live.path("notification").path("notificationId").asLong()).isEqualTo(3);
            assertThat(live.path("unreadCount").asLong()).isEqualTo(7);
            assertThat(next(localPhone).path("notification").path("notificationId").asLong()).isEqualTo(3);

            when(b.notifications().countUnread(601L, "CUSTOMER")).thenReturn(0L);
            b.publisher().unreadChanged(new NotificationEvents.UnreadChanged(601L, "CUSTOMER"));
            var badge = next(phone);
            assertThat(badge.path("type").asText()).isEqualTo("UNREAD_COUNT");
            assertThat(badge.path("unreadCount").asLong()).isEqualTo(0);
            assertThat(next(localPhone).path("type").asText()).isEqualTo("UNREAD_COUNT");
            assertThat(phone.messages.poll(500, TimeUnit.MILLISECONDS)).isNull();
            assertThat(localPhone.messages.poll(500, TimeUnit.MILLISECONDS)).isNull();
            session.close();
            localSession.close();
        }
    }

    @Test
    void withRedisDownServerStillStartsAndDeliversToItsOwnSockets() throws Exception {
        int closedPort;
        try (var probe = new java.net.ServerSocket(0)) { closedPort = probe.getLocalPort(); }
        try (var server = start("127.0.0.1", closedPort, "test:notifications:" + UUID.randomUUID())) {
            assertThat(server.context().getBean(RedisNotificationFanout.class).subscribed()).isFalse();
            when(server.service().unreadCount(602L, "CUSTOMER")).thenReturn(new UnreadCount(0));
            when(server.notifications().countUnread(602L, "CUSTOMER")).thenReturn(1L);
            var phone = new Client();
            var session = connect(phone, server, token(server, 602L, "CUSTOMER"));
            assertThat(next(phone).path("type").asText()).isEqualTo("UNREAD_COUNT");

            server.publisher().created(new NotificationEvents.Created(602L, "CUSTOMER", view(4)));
            var live = next(phone);
            assertThat(live.path("type").asText()).isEqualTo("NOTIFICATION");
            assertThat(live.path("notification").path("notificationId").asLong()).isEqualTo(4);
            session.close();
        }
    }

    private static void awaitSubscribed(Server server) throws InterruptedException {
        var fanout = server.context().getBean(RedisNotificationFanout.class);
        for (int i = 0; i < 100 && !fanout.subscribed(); i++) Thread.sleep(100);
        assertThat(fanout.subscribed()).as("subscribed to Redis").isTrue();
        Thread.sleep(200); // SUBSCRIBE acknowledged before isRunning flips, but give Redis a moment
    }

    private static boolean reachable(String host, int port) {
        try (var socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 500);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
