package com.jobhub.service.engagement;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;
import org.springframework.util.backoff.FixedBackOff;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Several servers: every server publishes socket messages to one Redis channel and every server (including the
 * sender) subscribes and delivers to the sockets connected to it.
 *
 * <p>Redis is never required for the API to run. If it is down at startup the server still starts and keeps retrying
 * the subscription; while publishing fails, messages go to this server's sockets only. Redis pub/sub is
 * fire-and-forget: a message lost meanwhile is still in the database and the app reloads the list on reconnect.
 */
@Component
@ConditionalOnProperty(name = "notifications.ws.broadcast", havingValue = "redis")
public class RedisNotificationFanout implements NotificationFanout, MessageListener {
    private static final Logger log = LoggerFactory.getLogger(RedisNotificationFanout.class);
    private static final long RETRY_SECONDS = 5;

    /** What travels over Redis: the inbox and the already-serialized socket message. */
    record Envelope(Long userId, String audience, String message) {}

    private final StringRedisTemplate redis;
    private final RedisConnectionFactory connections;
    private final NotificationSockets sockets;
    private final ObjectMapper mapper;
    private final String channel;
    private final ScheduledExecutorService retry = Executors.newSingleThreadScheduledExecutor(r -> {
        var thread = new Thread(r, "notification-redis-subscribe");
        thread.setDaemon(true);
        return thread;
    });
    private volatile RedisMessageListenerContainer listener;
    private volatile boolean stopped;

    public RedisNotificationFanout(StringRedisTemplate redis, RedisConnectionFactory connections,
                                   NotificationSockets sockets, ObjectMapper mapper,
                                   @Value("${notifications.ws.redis-channel:jobhub:notifications}") String channel) {
        this.redis = redis;
        this.connections = connections;
        this.sockets = sockets;
        this.mapper = mapper;
        this.channel = channel;
    }

    /** Subscribes off the startup path so an unreachable Redis never blocks or fails startup. */
    @EventListener(ApplicationReadyEvent.class)
    public void subscribe() {
        retry.execute(this::trySubscribe);
    }

    private void trySubscribe() {
        if (stopped) return;
        var container = new RedisMessageListenerContainer();
        try {
            container.setConnectionFactory(connections);
            container.addMessageListener(this, new ChannelTopic(channel));
            // Once subscribed, the container itself re-subscribes after Redis restarts.
            container.setRecoveryBackoff(new FixedBackOff(RETRY_SECONDS * 1000, FixedBackOff.UNLIMITED_ATTEMPTS));
            container.afterPropertiesSet();
            container.start();
            listener = container;
            log.info("Notification sockets subscribed to Redis channel {}", channel);
        } catch (Exception e) {
            destroy(container);
            log.warn("Notification Redis subscription failed ({}); retrying in {}s", e.getClass().getSimpleName(), RETRY_SECONDS);
            if (!stopped) retry.schedule(this::trySubscribe, RETRY_SECONDS, TimeUnit.SECONDS);
        }
    }

    boolean subscribed() {
        return listener != null && listener.isRunning();
    }

    @Override
    public void send(Long userId, String audience, Object message) {
        String json;
        try {
            json = mapper.writeValueAsString(message);
        } catch (Exception e) {
            log.warn("Notification socket message could not be serialized: {}", e.getClass().getSimpleName());
            return;
        }
        try {
            redis.convertAndSend(channel, mapper.writeValueAsString(new Envelope(userId, audience, json)));
            // Not subscribed (yet): our own echo will not come back, so deliver to this server's sockets directly.
            if (!subscribed()) sockets.sendJson(userId, audience, json);
        } catch (Exception e) {
            // Redis unavailable: at least reach the sockets on this server.
            log.warn("Notification Redis publish failed, delivering locally only: {}", e.getClass().getSimpleName());
            sockets.sendJson(userId, audience, json);
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        try {
            var envelope = mapper.readValue(message.getBody(), Envelope.class);
            if (envelope.userId() == null || envelope.audience() == null || envelope.message() == null) return;
            sockets.sendJson(envelope.userId(), envelope.audience(), envelope.message());
        } catch (Exception e) {
            log.warn("Notification Redis message ignored: {}", e.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void shutdown() {
        stopped = true;
        retry.shutdownNow();
        destroy(listener);
    }

    private static void destroy(RedisMessageListenerContainer container) {
        if (container == null) return;
        try {
            container.destroy();
        } catch (Exception ignored) {
            // Shutting down anyway.
        }
    }
}
