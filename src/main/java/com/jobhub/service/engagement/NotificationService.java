package com.jobhub.service.engagement;

import com.jobhub.dto.engagement.NotificationApi.*;
import com.jobhub.entity.engagement.Notification;
import com.jobhub.entity.job.BookingDispatchEvent;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.repository.engagement.NotificationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;

/**
 * Notification inbox for customers and providers. Rows are written from booking events in the same transaction
 * that saves the event, so an inbox entry exists exactly when the event (and its push) does.
 *
 * <p>Only events with an entry in the audience's catalog become inbox rows. Silent data events (OFFER_CANCELLED,
 * OFFER_ACCEPTED…), events the recipient caused themselves, and chat messages (which have their own unread counts)
 * are left out.
 */
@Service
@RequiredArgsConstructor
public class NotificationService {
    public static final String CUSTOMER = "CUSTOMER", PROVIDER = "PROVIDER";
    static final int MAX_PAGE_SIZE = 50;

    static final Map<String, String[]> CUSTOMER_TEXT = Map.ofEntries(
            Map.entry("PROVIDER_ACCEPTED", t("Provider found", "A provider accepted your request. Confirm and pay to secure your booking.")),
            Map.entry("BOOKING_CONFIRMED", t("Booking confirmed", "Your booking is confirmed. Open the app for the details.")),
            Map.entry("PROVIDER_EN_ROUTE", t("Provider on the way", "Your provider is on the way. Track them live in the app.")),
            Map.entry("PROVIDER_ARRIVED", t("Provider has arrived", "Share your start code to begin the service.")),
            Map.entry("BOOKING_STARTED", t("Service started", "Your booking is now in progress.")),
            Map.entry("COMPLETION_REQUESTED", t("Confirm completion", "Your provider marked the service as complete. Please confirm.")),
            Map.entry("BOOKING_COMPLETED", t("Booking completed", "Thank you. You can rate your provider in the app.")),
            Map.entry("BOOKING_CODE_REPLACED", t("New start code", "Your booking has a new start code. Open the app to see it.")),
            Map.entry("PAYMENT_FAILED", t("Payment failed", "Retry the payment or choose another method before the time runs out.")),
            Map.entry("PAYMENT_DEADLINE_EXTENDED", t("More time to pay", "Your payment window was extended. Open the app to pay.")),
            Map.entry("PAYMENT_REVIEW_REQUIRED", t("Payment under review", "We are checking your payment and will update your booking soon.")),
            Map.entry("DUPLICATE_PAYMENT_REVIEW", t("Payment under review", "We detected a possible duplicate payment and are reviewing it.")),
            Map.entry("BOOKING_PAYMENT_REVIEW", t("Payment under review", "Your booking is on hold while we review the payment.")),
            Map.entry("BOOKING_PAYMENT_FAILED", t("Booking cancelled", "Your booking was cancelled because the payment was not completed.")),
            Map.entry("BOOKING_CANCELLED", t("Booking cancelled", "Your booking was cancelled. Open the app to see the details and any refund to your wallet.")),
            Map.entry("BOOKING_AUTO_CANCELLED", t("Booking cancelled", "Your provider did not start the service in time. The full amount was refunded to your wallet.")),
            Map.entry("BOOKING_UNMATCHED", t("No provider available", "We could not find a provider for your request. Try again or choose another time.")),
            Map.entry("BOOKING_EXPIRED", t("Booking expired", "Your booking request expired. Open the app to book again.")),
            Map.entry("NO_SHOW_REPORTED", t("Provider could not reach you", "Your provider reported that the booking could not start. Open the app to respond.")),
            Map.entry("NO_SHOW_RESOLVED", t("No-show report resolved", "The no-show report on your booking was reviewed. Open the app for the outcome.")));

    static final Map<String, String[]> PROVIDER_TEXT = Map.ofEntries(
            Map.entry("BOOKING_OFFER", t("New booking request", "A customer requested your service. Accept before the offer expires.")),
            Map.entry("OFFER_EXPIRED", t("Booking request expired", "A booking request you received expired before it was accepted.")),
            Map.entry("PAYMENT_METHOD_CHANGED", t("Payment method changed", "The customer changed the payment method for this booking.")),
            Map.entry("PAYMENT_FAILED", t("Customer payment failed", "The customer's payment did not go through. They can retry before the payment window closes.")),
            Map.entry("BOOKING_CONFIRMED", t("Booking confirmed", "The customer paid and the booking is confirmed. Open the app for the details.")),
            Map.entry("BOOKING_COMPLETED", t("Booking completed", "The customer confirmed the service is complete.")),
            Map.entry("BOOKING_CANCELLED_BY_CUSTOMER", t("Booking cancelled by customer", "The customer cancelled this booking. Your slot is free again.")),
            Map.entry("PROVIDER_BOOKING_AUTO_CANCELLED", t("Booking cancelled automatically", "You did not start this booking in time, so it was cancelled and the customer was refunded.")),
            Map.entry("NO_SHOW_CUSTOMER_RESPONDED", t("Customer responded", "The customer responded to your no-show report.")),
            Map.entry("NO_SHOW_CLAIM_APPROVED", t("No-show report approved", "Your no-show report was approved. Your share was added to your wallet.")),
            Map.entry("NO_SHOW_CLAIM_REJECTED", t("No-show report rejected", "Your no-show report was rejected. Open the app for the details.")));

    private final NotificationRepository notifications;
    private final ApplicationEventPublisher events;

    private static String[] t(String title, String message) {
        return new String[]{title, message};
    }

    /**
     * Adds an inbox row for a saved booking event. The recipient is the customer when the event's user owns the
     * booking request, otherwise a provider. Call after the event is saved (it needs the event id).
     */
    @Transactional
    public void record(BookingDispatchEvent event, Long customerUserId, Long jobId) {
        if (event.getUserId() == null || event.getEventId() == null) return;
        String audience = event.getUserId().equals(customerUserId) ? CUSTOMER : PROVIDER;
        String[] text = (CUSTOMER.equals(audience) ? CUSTOMER_TEXT : PROVIDER_TEXT).get(event.getEventType());
        if (text == null || notifications.existsByEventId(event.getEventId())) return;
        var n = new Notification();
        n.setUserId(event.getUserId());
        n.setAudience(audience);
        n.setNotificationType(event.getEventType());
        n.setTitle(text[0]);
        n.setMessage(text[1]);
        n.setEventId(event.getEventId());
        n.setRequestId(event.getRequestId());
        n.setJobId(jobId != null ? jobId : event.getJobId());
        n.setReferenceType("BOOKING_REQUEST");
        n.setReferenceId(event.getRequestId());
        notifications.save(n);
        events.publishEvent(new NotificationEvents.Created(n.getUserId(), audience, view(n)));
    }

    /**
     * Adds an inbox row that does not come from a booking event (for example a withdrawal paid or rejected by
     * finance). audience is CUSTOMER or PROVIDER; referenceType/referenceId point at the subject.
     */
    @Transactional
    public void recordAccountNotice(Long userId, String audience, String type, String title, String message,
                                    String referenceType, Long referenceId) {
        if (userId == null) return;
        var n = new Notification();
        n.setUserId(userId);
        n.setAudience(PROVIDER.equals(audience) ? PROVIDER : CUSTOMER);
        n.setNotificationType(type);
        n.setTitle(title);
        n.setMessage(message);
        n.setReferenceType(referenceType);
        n.setReferenceId(referenceId);
        notifications.save(n);
        events.publishEvent(new NotificationEvents.Created(n.getUserId(), n.getAudience(), view(n)));
    }

    @Transactional(readOnly = true)
    public Page<NotificationView> list(Long userId, String audience, boolean unreadOnly, int page, int size) {
        var pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), MAX_PAGE_SIZE));
        return notifications.inbox(userId, audience, unreadOnly, pageable).map(NotificationService::view);
    }

    @Transactional(readOnly = true)
    public UnreadCount unreadCount(Long userId, String audience) {
        return new UnreadCount(notifications.countUnread(userId, audience));
    }

    @Transactional
    public NotificationView markRead(Long userId, String audience, Long notificationId) {
        var n = owned(userId, audience, notificationId);
        if (!n.isRead()) {
            n.setRead(true);
            n.setReadAt(LocalDateTime.now());
            events.publishEvent(new NotificationEvents.UnreadChanged(userId, audience));
        }
        return view(n);
    }

    @Transactional
    public ReadAll markAllRead(Long userId, String audience) {
        int updated = notifications.markAllRead(userId, audience, LocalDateTime.now());
        if (updated > 0) events.publishEvent(new NotificationEvents.UnreadChanged(userId, audience));
        return new ReadAll(updated, notifications.countUnread(userId, audience));
    }

    @Transactional
    public void delete(Long userId, String audience, Long notificationId) {
        var n = owned(userId, audience, notificationId);
        notifications.delete(n);
        if (!n.isRead()) events.publishEvent(new NotificationEvents.UnreadChanged(userId, audience));
    }

    private Notification owned(Long userId, String audience, Long notificationId) {
        return notifications.findByNotificationIdAndUserIdAndAudience(notificationId, userId, audience)
                .orElseThrow(() -> new ResourceNotFoundException("Notification not found", "NOTIFICATION_NOT_FOUND"));
    }

    /** Timestamps are stored as server-local LocalDateTime (CreatedEntity); expose them as UTC instants. */
    private static NotificationView view(Notification n) {
        var zone = ZoneId.systemDefault();
        return new NotificationView(n.getNotificationId(), n.getNotificationType(), n.getTitle(), n.getMessage(),
                n.getRequestId(), n.getJobId(), n.isRead(),
                n.getReadAt() == null ? null : n.getReadAt().atZone(zone).toInstant(),
                n.getCreatedAt() == null ? null : n.getCreatedAt().atZone(zone).toInstant());
    }
}
