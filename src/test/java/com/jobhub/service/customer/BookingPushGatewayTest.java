package com.jobhub.service.customer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobhub.entity.job.BookingDispatchEvent;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class BookingPushGatewayTest {
    private static final Instant NOW = Instant.parse("2026-12-06T10:00:00Z");
    private final BookingPushGateway gateway = new BookingPushGateway(new ObjectMapper(), "", "");

    @Test void cancellationsAndOutcomesAreVisibleButRevocationsStaySilent() {
        assertThat(BookingPushGateway.VISIBLE).containsKeys("BOOKING_CANCELLED", "BOOKING_CANCELLED_BY_CUSTOMER",
                "BOOKING_UNMATCHED", "BOOKING_EXPIRED", "BOOKING_STARTED", "PROVIDER_ACCEPTED", "BOOKING_OFFER");
        assertThat(BookingPushGateway.VISIBLE).doesNotContainKeys("OFFER_CANCELLED", "OFFER_EXPIRED", "BOOKING_CODE_REPLACED");
        BookingPushGateway.VISIBLE.values().forEach(text -> {
            assertThat(text).hasSize(2);
            assertThat(text[0]).isNotBlank();
            assertThat(text[1]).isNotBlank();
        });
    }

    @Test void enabledByEitherTheKeyJsonOrTheKeyFile() {
        assertThat(gateway.enabled()).isFalse();
        assertThat(new BookingPushGateway(new ObjectMapper(), "  ", " ").enabled()).isFalse();
        assertThat(new BookingPushGateway(new ObjectMapper(), "", "{\"project_id\":\"x\"}").enabled()).isTrue();
        assertThat(new BookingPushGateway(new ObjectMapper(), "/run/secrets/fcm.json", "").enabled()).isTrue();
    }

    @Test void ringingOfferIsDataOnlyOnAndroidAndATimeSensitiveRingtoneAlertOnIos() {
        var message = gateway.message("device-token", event("BOOKING_OFFER", NOW.plusSeconds(60)), NOW);

        assertThat(message.has("notification")).isFalse();
        assertThat(message.path("data").path("type").asText()).isEqualTo("BOOKING_OFFER");
        assertThat(message.path("data").path("offerId").asText()).isEqualTo("9");
        assertThat(message.path("data").path("expiresAt").asText()).isEqualTo("2026-12-06T10:01:00Z");
        assertThat(message.path("data").path("title").asText()).isEqualTo("New booking request");
        assertThat(message.path("data").path("body").asText()).isNotBlank();

        var android = message.path("android");
        assertThat(android.path("priority").asText()).isEqualTo("HIGH");
        assertThat(android.path("ttl").asText()).isEqualTo("60s");
        assertThat(android.has("notification")).isFalse();

        var apns = message.path("apns");
        assertThat(apns.path("headers").path("apns-push-type").asText()).isEqualTo("alert");
        assertThat(apns.path("headers").path("apns-priority").asText()).isEqualTo("10");
        var aps = apns.path("payload").path("aps");
        assertThat(aps.path("alert").path("title").asText()).isEqualTo("New booking request");
        assertThat(aps.path("sound").asText()).isEqualTo("booking_ring.caf");
        assertThat(aps.path("interruption-level").asText()).isEqualTo("time-sensitive");
    }

    @Test void otherVisibleEventsKeepTheSystemNotification() {
        var message = gateway.message("device-token", event("BOOKING_CONFIRMED", null), NOW);

        assertThat(message.path("notification").path("title").asText()).isEqualTo("Booking confirmed");
        assertThat(message.path("data").path("title").asText()).isEqualTo("Booking confirmed");
        assertThat(message.path("android").path("ttl").asText()).isEqualTo("300s");
        assertThat(message.path("android").path("notification").path("channel_id").asText()).isEqualTo("booking_updates");
        assertThat(message.path("apns").path("payload").path("aps").path("sound").asText()).isEqualTo("default");
        assertThat(message.path("apns").path("payload").path("aps").has("interruption-level")).isFalse();
    }

    @Test void revocationIsASilentDataMessage() {
        var message = gateway.message("device-token", event("OFFER_CANCELLED", null), NOW);

        assertThat(message.has("notification")).isFalse();
        assertThat(message.path("data").has("title")).isFalse();
        assertThat(message.path("android").has("notification")).isFalse();
        assertThat(message.path("apns").path("headers").path("apns-priority").asText()).isEqualTo("5");
        assertThat(message.path("apns").path("payload").path("aps").has("alert")).isFalse();
        assertThat(message.path("apns").path("payload").path("aps").path("content-available").asInt()).isEqualTo(1);
    }

    private static BookingDispatchEvent event(String type, Instant expiresAt) {
        BookingDispatchEvent event = new BookingDispatchEvent();
        event.setEventId(5L);
        event.setRequestId(7L);
        event.setOfferId(9L);
        event.setEventType(type);
        event.setExpiresAt(expiresAt);
        return event;
    }
}
