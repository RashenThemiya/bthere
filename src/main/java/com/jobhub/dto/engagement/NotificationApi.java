package com.jobhub.dto.engagement;

import java.time.Instant;

public final class NotificationApi {
    private NotificationApi() {}

    /**
     * type is the booking event type (BOOKING_CONFIRMED, BOOKING_OFFER…); the app routes on it together with
     * requestId / jobId. jobId is null until the booking request has a job.
     */
    public record NotificationView(Long notificationId, String type, String title, String message,
                                   Long requestId, Long jobId, boolean read, Instant readAt, Instant createdAt) {}

    public record UnreadCount(long unreadCount) {}

    public record ReadAll(int updated, long unreadCount) {}

    // ---------- WebSocket messages (server → app) ----------

    /** type = "NOTIFICATION": a new inbox row, with the unread count after it. */
    public record SocketNotification(String type, NotificationView notification, long unreadCount) {
        public SocketNotification(NotificationView notification, long unreadCount) {
            this("NOTIFICATION", notification, unreadCount);
        }
    }

    /** type = "UNREAD_COUNT": sent on connect and whenever rows are read or deleted (on any device). */
    public record SocketUnreadCount(String type, long unreadCount) {
        public SocketUnreadCount(long unreadCount) {
            this("UNREAD_COUNT", unreadCount);
        }
    }

    /** type = "PONG": reply to an app-sent {"type":"PING"}. */
    public record SocketPong(String type) {
        public static final SocketPong INSTANCE = new SocketPong("PONG");
    }
}
