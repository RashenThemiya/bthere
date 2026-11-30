package com.jobhub.service.engagement;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Single server: the sockets are all in this process. */
@Component
@ConditionalOnProperty(name = "notifications.ws.broadcast", havingValue = "local", matchIfMissing = true)
public class LocalNotificationFanout implements NotificationFanout {
    private final NotificationSockets sockets;

    public LocalNotificationFanout(NotificationSockets sockets) {
        this.sockets = sockets;
    }

    @Override
    public void send(Long userId, String audience, Object message) {
        sockets.send(userId, audience, message);
    }

    @Override
    public boolean mayHaveSockets(Long userId, String audience) {
        return sockets.count(userId, audience) > 0;
    }
}
