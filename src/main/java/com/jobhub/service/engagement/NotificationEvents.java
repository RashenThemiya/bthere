package com.jobhub.service.engagement;

import com.jobhub.dto.engagement.NotificationApi.NotificationView;

/** Application events published by {@link NotificationService}; delivered to live sockets after commit. */
public final class NotificationEvents {
    private NotificationEvents() {}

    /** A new inbox row was created. */
    public record Created(Long userId, String audience, NotificationView notification) {}

    /** Rows were read or deleted, so the unread badge may have changed. */
    public record UnreadChanged(Long userId, String audience) {}
}
