package com.jobhub.service.engagement;

import com.jobhub.dto.engagement.NotificationApi.SocketNotification;
import com.jobhub.dto.engagement.NotificationApi.SocketUnreadCount;
import com.jobhub.repository.engagement.NotificationRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Sends notification changes to open sockets once the transaction that made them has committed, so the app never
 * sees a row that was rolled back. Sending runs on its own thread, so a slow socket or Redis never delays a booking.
 * {@link NotificationFanout} decides whether the message goes to this server's sockets only or to every server.
 */
@Component
public class NotificationSocketPublisher {
    private static final Logger log = LoggerFactory.getLogger(NotificationSocketPublisher.class);

    private final NotificationFanout fanout;
    private final NotificationRepository notifications;
    /** One thread keeps messages in order; when the queue is full the oldest pending message is dropped. */
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(1000), r -> {
                var thread = new Thread(r, "notification-sockets");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.DiscardOldestPolicy());

    public NotificationSocketPublisher(NotificationFanout fanout, NotificationRepository notifications) {
        this.fanout = fanout;
        this.notifications = notifications;
    }

    @TransactionalEventListener
    public void created(NotificationEvents.Created event) {
        if (!fanout.mayHaveSockets(event.userId(), event.audience())) return;
        run(() -> fanout.send(event.userId(), event.audience(),
                new SocketNotification(event.notification(), notifications.countUnread(event.userId(), event.audience()))));
    }

    @TransactionalEventListener
    public void unreadChanged(NotificationEvents.UnreadChanged event) {
        if (!fanout.mayHaveSockets(event.userId(), event.audience())) return;
        run(() -> fanout.send(event.userId(), event.audience(),
                new SocketUnreadCount(notifications.countUnread(event.userId(), event.audience()))));
    }

    private void run(Runnable task) {
        executor.execute(() -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                log.warn("Notification socket delivery failed: {}", e.getClass().getSimpleName());
            }
        });
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
