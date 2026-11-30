package com.jobhub.service.engagement;

/**
 * Delivers a socket message to every open socket of an inbox, wherever it is connected.
 * Chosen by {@code notifications.ws.broadcast}: {@link LocalNotificationFanout} (one server, default) or
 * {@link RedisNotificationFanout} (several servers).
 */
public interface NotificationFanout {
    void send(Long userId, String audience, Object message);

    /** False when no server can have a socket for this inbox, so building the message can be skipped. */
    default boolean mayHaveSockets(Long userId, String audience) {
        return true;
    }
}
