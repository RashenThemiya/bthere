package com.jobhub.payments;

import com.jobhub.payments.PaymentReturnLinks.Flow;
import org.junit.jupiter.api.Test;
import java.time.*;
import static org.assertj.core.api.Assertions.*;

class PaymentReturnLinksTest {
    static final String BASE = "https://api.example.test/api/v1/payments/genie/return";
    static final Instant NOW = Instant.parse("2026-12-27T10:00:00Z");
    PaymentReturnLinks links(boolean on, String key, Instant at) {
        return new PaymentReturnLinks(on, key, "booking-key", "https://links.example.test/", "bthere", Clock.fixed(at, ZoneOffset.UTC));
    }
    static String token(String url) { return url.substring(url.indexOf("?r=") + 3); }

    @Test void offKeepsTheConfiguredRedirectUrlExactly() {
        var l = links(false, "", NOW);
        assertThat(l.enabled()).isFalse();
        assertThat(l.redirectUrl(BASE, Flow.BOOKING, 7L, 5L)).isEqualTo(BASE);
        assertThat(new PaymentReturnLinks(true, "", "", "", "", Clock.systemUTC()).redirectUrl(BASE, Flow.BOOKING, 7L, 5L)).isEqualTo(BASE);
    }

    @Test void everyFlowRoundTripsAndTheUrlRevealsNothing() {
        var l = links(true, "", NOW);
        for (Flow f : Flow.values()) {
            String url = l.redirectUrl(BASE, f, f == Flow.ADD_CARD ? null : 123456L, 5L);
            assertThat(url).startsWith(BASE + "?r=").doesNotContain("123456").doesNotContain(f.name()).doesNotContain("BR-");
            var t = l.read(token(url)).orElseThrow();
            assertThat(t.flow()).isEqualTo(f); assertThat(t.userId()).isEqualTo(5L);
            assertThat(t.refId()).isEqualTo(f == Flow.ADD_CARD ? null : 123456L);
        }
        assertThat(l.redirectUrl(BASE, Flow.TOPUP, 1L, 5L)).isNotEqualTo(l.redirectUrl(BASE, Flow.TOPUP, 1L, 5L));
    }

    @Test void forgedEditedExpiredOrForeignTokensAreRejected() {
        var l = links(true, "", NOW);
        String t = token(l.redirectUrl(BASE, Flow.BOOKING, 7L, 5L));
        char c = t.charAt(20);
        assertThat(l.read(t.substring(0, 20) + (c == 'A' ? 'B' : 'A') + t.substring(21))).isEmpty();
        assertThat(l.read("x".repeat(60))).isEmpty();
        assertThat(l.read(null)).isEmpty();
        assertThat(links(true, "other-key", NOW).read(t)).isEmpty();
        assertThat(links(true, "", NOW.plus(Duration.ofHours(23))).read(t)).isPresent();
        PaymentReturnLinks later = links(true, "", NOW.plus(PaymentReturnLinks.LIFETIME));
        assertThat(later.read(t)).isEmpty();
    }

    @Test void appLinksUseTheLinkHostAndSchemeFallback() {
        var l = links(true, "", NOW);
        assertThat(l.appLink(Flow.BOOKING_SAVED_CARD, "tok")).isEqualTo("https://links.example.test/pay/booking-saved-card?r=tok");
        assertThat(l.schemeLink(Flow.ADD_CARD, "tok")).isEqualTo("bthere://pay/add-card?r=tok");
        var none = new PaymentReturnLinks(true, "", "k", "http://insecure.test", "", Clock.systemUTC());
        assertThat(none.appLink(Flow.TOPUP, "tok")).isNull(); assertThat(none.schemeLink(Flow.TOPUP, "tok")).isNull();
    }
}
