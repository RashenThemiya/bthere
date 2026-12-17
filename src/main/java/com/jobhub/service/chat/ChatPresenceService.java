package com.jobhub.service.chat;

import com.jobhub.entity.chat.ChatPresence;
import com.jobhub.exception.ApiException;
import com.jobhub.repository.chat.ChatPresenceRepository;
import com.jobhub.security.AuthenticatedUser;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Chat presence from app heartbeats. A participant is ONLINE while their app for that role reported FOREGROUND within
 * the last {@link #TTL}; OFFLINE after a BACKGROUND report, a logout or a stale heartbeat; UNKNOWN when never reported.
 */
@Service
@RequiredArgsConstructor
public class ChatPresenceService {
    public static final Duration HEARTBEAT_INTERVAL = Duration.ofSeconds(30);
    public static final Duration TTL = Duration.ofSeconds(90);
    static final String FOREGROUND = "FOREGROUND";
    static final String OFFLINE = "OFFLINE";

    private final ChatPresenceRepository presence;

    public record Presence(String state, Instant updatedAt) {
        public static final Presence UNKNOWN = new Presence("UNKNOWN", null);
    }

    public record Reported(String app, String presence, Instant expiresAt, int heartbeatIntervalSeconds) {}

    @Transactional
    public Reported report(AuthenticatedUser user, String app, String state) {
        String resolved = app(user, app);
        Instant now = Instant.now();
        var row = presence.findById(new ChatPresence.Key(user.id(), resolved)).orElseGet(() -> {
            var p = new ChatPresence();
            p.setUserId(user.id());
            p.setApp(resolved);
            return p;
        });
        boolean foreground = FOREGROUND.equals(state);
        row.setState(foreground ? FOREGROUND : OFFLINE);
        row.setLastSeenAt(now);
        presence.save(row);
        return new Reported(resolved, foreground ? "ONLINE" : "OFFLINE", foreground ? now.plus(TTL) : null,
                (int) HEARTBEAT_INTERVAL.toSeconds());
    }

    /** Logout, logout-all, recovery and security revocation take every app of the user offline. */
    @Transactional
    public void offline(Long userId) {
        if (userId != null) presence.markOffline(userId, Instant.now());
    }

    /** Presence keyed by "userId:APP" (APP is CUSTOMER or PROVIDER). */
    public Map<String, Presence> lookup(Collection<Long> userIds) {
        var ids = userIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return Map.of();
        Instant now = Instant.now();
        Map<String, Presence> result = new HashMap<>();
        for (var p : presence.findAllByUserIdIn(ids)) {
            boolean online = FOREGROUND.equals(p.getState()) && p.getLastSeenAt().plus(TTL).isAfter(now);
            Instant updated = online || OFFLINE.equals(p.getState()) ? p.getLastSeenAt() : p.getLastSeenAt().plus(TTL);
            result.put(key(p.getUserId(), p.getApp()), new Presence(online ? "ONLINE" : "OFFLINE", updated));
        }
        return result;
    }

    static String key(Long userId, String app) { return userId + ":" + app; }

    private static String app(AuthenticatedUser user, String app) {
        boolean provider = user.roles().contains("SERVICE_PROVIDER"), customer = user.roles().contains("CUSTOMER");
        if (app == null) {
            if (provider == customer) throw new ApiException(HttpStatus.BAD_REQUEST, "PRESENCE_APP_REQUIRED",
                    "Specify the Customer or Provider application");
            return provider ? "PROVIDER" : "CUSTOMER";
        }
        if ("PROVIDER".equals(app) && !provider || "CUSTOMER".equals(app) && !customer)
            throw new ApiException(HttpStatus.FORBIDDEN, "PRESENCE_APP_FORBIDDEN", "Application does not match this account");
        return app;
    }
}
