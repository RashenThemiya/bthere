package com.jobhub.service.engagement;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Open notification WebSockets, keyed by user and inbox, for this server instance. Cross-instance delivery is
 * provided by the configured NotificationFanout implementation.
 */
@Component
public class NotificationSockets {
    public static final String AUDIENCE = "notifications.audience";
    public static final String USER_ID = "notifications.userId";
    public static final String EXPIRES_AT = "notifications.expiresAt";
    public static final String SESSION_ID = "notifications.sessionId";
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.jobhub.repository.auth.UserRepository users;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.jobhub.repository.auth.UserSessionRepository sessions;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.jobhub.repository.access.UserRoleRepository roles;
    /** App-defined close code: the access token expired; reconnect with a fresh token. */
    public static final CloseStatus TOKEN_EXPIRED = new CloseStatus(4401, "Token expired");
    static final int MAX_SOCKETS_PER_INBOX = 5;
    private static final int SEND_TIME_LIMIT_MS = 10_000, BUFFER_LIMIT_BYTES = 256 * 1024;
    private static final Logger log = LoggerFactory.getLogger(NotificationSockets.class);

    record Inbox(Long userId, String audience) {}

    private static final String SEQUENCE = "notifications.sequence";

    private final Map<Inbox, Map<String, WebSocketSession>> inboxes = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong sequence = new java.util.concurrent.atomic.AtomicLong();
    private final ObjectMapper mapper;

    public NotificationSockets(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /** Registers a session and returns the thread-safe wrapper to send through. Oldest sockets beyond the cap close. */
    public WebSocketSession add(Long userId, String audience, WebSocketSession raw) {
        raw.getAttributes().put(USER_ID, userId);
        raw.getAttributes().put(AUDIENCE, audience);
        raw.getAttributes().put(SEQUENCE, sequence.incrementAndGet());
        var session = new ConcurrentWebSocketSessionDecorator(raw, SEND_TIME_LIMIT_MS, BUFFER_LIMIT_BYTES);
        var evicted = new ArrayList<WebSocketSession>();
        // Add and remove must both update the inbox atomically. Otherwise removal
        // of the last old socket can detach the map while a new socket is added.
        inboxes.compute(new Inbox(userId, audience), (key, existing) -> {
            var sessions = existing == null ? new ConcurrentHashMap<String, WebSocketSession>() : existing;
            sessions.put(raw.getId(), session);
            if (sessions.size() > MAX_SOCKETS_PER_INBOX) {
                sessions.values().stream()
                        .filter(s -> !s.getId().equals(raw.getId()))
                        .min(Comparator.comparingLong(s -> (Long) s.getAttributes().get(SEQUENCE)))
                        .ifPresent(s -> {
                            if (sessions.remove(s.getId(), s)) evicted.add(s);
                        });
            }
            return sessions;
        });
        // Closing calls remove(), so do it outside ConcurrentHashMap.compute.
        evicted.forEach(s -> close(s, CloseStatus.POLICY_VIOLATION.withReason("Too many connections")));
        return session;
    }

    public void remove(WebSocketSession session) {
        var inbox = inbox(session);
        if (inbox == null) return;
        inboxes.computeIfPresent(inbox, (k, sessions) -> {
            sessions.remove(session.getId());
            return sessions.isEmpty() ? null : sessions;
        });
    }

    public int count(Long userId, String audience) {
        var sessions = inboxes.get(new Inbox(userId, audience));
        return sessions == null ? 0 : sessions.size();
    }

    /** Sends one message, serialized as JSON, to every open socket of this inbox on this server. */
    public void send(Long userId, String audience, Object message) {
        if (count(userId, audience) == 0) return;
        try {
            sendJson(userId, audience, mapper.writeValueAsString(message));
        } catch (Exception e) {
            log.warn("Notification socket message could not be serialized: {}", e.getClass().getSimpleName());
        }
    }

    /** Sends an already-serialized JSON message to every open socket of this inbox on this server. */
    public void sendJson(Long userId, String audience, String json) {
        var sessions = inboxes.get(new Inbox(userId, audience));
        if (sessions == null || sessions.isEmpty()) return;
        var text = new TextMessage(json);
        for (var session : List.copyOf(sessions.values())) send(session, text);
    }

    /** Sends to one socket through its registered thread-safe wrapper (pass the raw or the wrapped session). */
    public void send(WebSocketSession session, Object message) {
        var inbox = inbox(session);
        var sessions = inbox == null ? null : inboxes.get(inbox);
        var registered = sessions == null ? null : sessions.get(session.getId());
        if (registered == null) return;
        session = registered;
        try {
            send(session, new TextMessage(mapper.writeValueAsString(message)));
        } catch (Exception e) {
            log.warn("Notification socket message could not be serialized: {}", e.getClass().getSimpleName());
        }
    }

    private void send(WebSocketSession session, WebSocketMessage<?> message) {
        if (!session.isOpen()) {
            remove(session);
            return;
        }
        if(!authorized(session)) {close(session,TOKEN_EXPIRED.withReason("Authentication ended"));return;}
        try {
            session.sendMessage(message);
        } catch (Exception e) {
            close(session, CloseStatus.SESSION_NOT_RELIABLE);
        }
    }
    private boolean authorized(WebSocketSession session) {
        var attributes=session.getAttributes();
        if(attributes.get(EXPIRES_AT) instanceof Instant expiry && !Instant.now().isBefore(expiry))return false;
        try {
            if(attributes.get(USER_ID) instanceof Long user) {
                if(users!=null && users.findById(user).filter(u -> "ACTIVE".equals(u.getStatus())).isEmpty())return false;
                if(roles!=null) {
                    String role="PROVIDER".equals(attributes.get(AUDIENCE))?"SERVICE_PROVIDER":"CUSTOMER";
                    if(!roles.findActiveRoleNamesByUserId(user).contains(role))return false;
                }
                if(sessions!=null && attributes.get(SESSION_ID) instanceof Long id)
                    return sessions.findById(id).filter(s -> user.equals(s.getUserId())&&s.getRevokedAt()==null
                            && s.getExpiresAt()!=null&&s.getExpiresAt().isAfter(java.time.LocalDateTime.now())).isPresent();
            }
            return true;
        } catch(RuntimeException unavailable) {return false;}
    }

    /** Keeps connections alive through proxies and closes sockets whose access token has expired. */
    @Scheduled(fixedDelayString = "${notifications.ws.ping-ms:25000}")
    public void heartbeat() {
        var now = Instant.now();
        var ping = new PingMessage(ByteBuffer.allocate(0));
        for (var sessions : List.copyOf(inboxes.values())) {
            for (var session : List.copyOf(sessions.values())) {
                if (session.getAttributes().get(EXPIRES_AT) instanceof Instant expiry && !now.isBefore(expiry)) {
                    close(session, TOKEN_EXPIRED);
                } else {
                    send(session, ping);
                }
            }
        }
    }

    private void close(WebSocketSession session, CloseStatus status) {
        remove(session);
        try {
            session.close(status);
        } catch (Exception ignored) {
            // Already closed or the transport is gone.
        }
    }

    private static Inbox inbox(WebSocketSession session) {
        var attributes = session.getAttributes();
        if (attributes.get(USER_ID) instanceof Long userId && attributes.get(AUDIENCE) instanceof String audience) {
            return new Inbox(userId, audience);
        }
        return null;
    }
}
