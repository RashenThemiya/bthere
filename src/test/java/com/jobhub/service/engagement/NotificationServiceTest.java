package com.jobhub.service.engagement;

import com.jobhub.entity.engagement.Notification;
import com.jobhub.entity.job.BookingDispatchEvent;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.repository.engagement.NotificationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {
    static final long CUSTOMER_USER = 10L, PROVIDER_USER = 20L;

    @Mock NotificationRepository notifications;
    @Mock ApplicationEventPublisher events;
    @InjectMocks NotificationService service;

    private static BookingDispatchEvent event(long id, long userId, String type) {
        var e = new BookingDispatchEvent();
        e.setEventId(id); e.setUserId(userId); e.setRequestId(5L); e.setEventType(type);
        return e;
    }

    private Notification saved() {
        var captor = ArgumentCaptor.forClass(Notification.class);
        verify(notifications).save(captor.capture());
        return captor.getValue();
    }

    @Test
    void bookingOwnerGetsCustomerInboxRowWithCustomerWording() {
        service.record(event(1, CUSTOMER_USER, "BOOKING_CONFIRMED"), CUSTOMER_USER, 7L);
        var n = saved();
        assertThat(n.getAudience()).isEqualTo("CUSTOMER");
        assertThat(n.getUserId()).isEqualTo(CUSTOMER_USER);
        assertThat(n.getMessage()).startsWith("Your booking is confirmed");
        assertThat(n.getRequestId()).isEqualTo(5L);
        assertThat(n.getJobId()).isEqualTo(7L);
        assertThat(n.getEventId()).isEqualTo(1L);
        assertThat(n.isRead()).isFalse();
        var published = ArgumentCaptor.forClass(NotificationEvents.Created.class);
        verify(events).publishEvent(published.capture());
        assertThat(published.getValue().audience()).isEqualTo("CUSTOMER");
        assertThat(published.getValue().notification().type()).isEqualTo("BOOKING_CONFIRMED");
    }

    @Test
    void otherRecipientGetsProviderInboxRowWithProviderWording() {
        service.record(event(2, PROVIDER_USER, "BOOKING_CONFIRMED"), CUSTOMER_USER, 7L);
        var n = saved();
        assertThat(n.getAudience()).isEqualTo("PROVIDER");
        assertThat(n.getMessage()).startsWith("The customer paid");
    }

    @Test
    void silentAndSelfCausedEventsAreSkipped() {
        service.record(event(3, PROVIDER_USER, "OFFER_CANCELLED"), CUSTOMER_USER, null);
        service.record(event(4, PROVIDER_USER, "COMPLETION_REQUESTED"), CUSTOMER_USER, 7L);
        verify(notifications, never()).save(any());
    }
    @Test
    void chatPushEventsAlsoCreateRecoverableInboxRows() {
        service.record(event(5,CUSTOMER_USER,"CHAT_MESSAGE_FROM_PROVIDER"),CUSTOMER_USER,7L);
        assertThat(saved().getNotificationType()).isEqualTo("CHAT_MESSAGE_FROM_PROVIDER");
    }

    @Test
    void sameEventIsRecordedOnce() {
        when(notifications.existsByEventId(6L)).thenReturn(true);
        service.record(event(6, PROVIDER_USER, "BOOKING_OFFER"), CUSTOMER_USER, null);
        verify(notifications, never()).save(any());
    }

    @Test
    void markReadSetsReadOnceAndKeepsFirstReadTime() {
        var n = new Notification();
        n.setNotificationId(9L);
        when(notifications.findByNotificationIdAndUserIdAndAudience(9L, CUSTOMER_USER, "CUSTOMER")).thenReturn(Optional.of(n));
        var first = service.markRead(CUSTOMER_USER, "CUSTOMER", 9L);
        assertThat(first.read()).isTrue();
        var readAt = n.getReadAt();
        service.markRead(CUSTOMER_USER, "CUSTOMER", 9L);
        assertThat(n.getReadAt()).isEqualTo(readAt);
        // Only the first read changes the badge.
        verify(events, times(1)).publishEvent(new NotificationEvents.UnreadChanged(CUSTOMER_USER, "CUSTOMER"));
    }

    @Test
    void anotherInboxsNotificationIsNotFound() {
        when(notifications.findByNotificationIdAndUserIdAndAudience(9L, CUSTOMER_USER, "PROVIDER")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.markRead(CUSTOMER_USER, "PROVIDER", 9L)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.delete(CUSTOMER_USER, "PROVIDER", 9L)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void bookingOfferContextIsExposedAsNotificationData() {
        var at = java.time.Instant.parse("2026-12-06T10:00:00.123Z");
        var context = com.jobhub.service.customer.OfferTiming.context(at, at.plusSeconds(60), 3L, 12L, null);
        service.record(event(9, PROVIDER_USER, "BOOKING_OFFER"), CUSTOMER_USER, null, context);
        var published = ArgumentCaptor.forClass(NotificationEvents.Created.class);
        verify(events).publishEvent(published.capture());
        assertThat(published.getValue().notification().data()).containsExactly(
                java.util.Map.entry("offeredAt", "2026-12-06T10:00:00.123Z"),
                java.util.Map.entry("expiresAt", "2026-12-06T10:01:00.123Z"),
                java.util.Map.entry("responseWindowSeconds", "60"),
                java.util.Map.entry("serviceTypeId", "3"),
                java.util.Map.entry("optionId", "12"));
        assertThat(saved().getContextJson()).doesNotContain("marketId");
    }

    @Test
    void bookingEventsWithoutContextKeepEmptyData() {
        service.record(event(10, PROVIDER_USER, "BOOKING_CONFIRMED"), CUSTOMER_USER, 7L);
        assertThat(saved().getContextJson()).isNull();
    }
}
