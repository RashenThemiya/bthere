package com.jobhub.payments;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;

/**
 * Transaction-specific return links for Genie hosted pages. The browser comes back to
 * {@code booking.genie.redirect-url?r=<token>}; the token is AES-GCM encrypted and authenticated, so it reveals nothing
 * (no card id, payment token, order id or customer detail) and cannot be forged or edited. It only says which flow and
 * record to show to which user: the app still asks the server for the outcome, and a browser return never proves payment.
 * <p>Off unless {@code payments.return-links.enabled=true}: then Genie gets exactly the configured redirect URL, as before.
 */
@Component
public class PaymentReturnLinks {
    public enum Flow { ADD_CARD, BOOKING, BOOKING_SAVED_CARD, TOPUP, TOPUP_SAVED_CARD;
        public String path() { return name().toLowerCase(Locale.ROOT).replace('_', '-'); }
    }
    /** What a valid token says. refId is the booking request id or top-up intent id; null for an add-card page. */
    public record Ticket(Flow flow, Long refId, Long userId, Instant expiresAt) {}

    static final Duration LIFETIME = Duration.ofHours(24);
    private static final byte[] LABEL = "bthere-payment-return-v1".getBytes(StandardCharsets.UTF_8);
    private static final byte[] AAD = "payment-return".getBytes(StandardCharsets.UTF_8);
    private static final byte VERSION = 1;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final boolean enabled;
    private final SecretKeySpec key;
    private final String appLinkBase, appScheme;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public PaymentReturnLinks(@Value("${payments.return-links.enabled:false}") boolean enabled,
                              @Value("${payments.return-links.key:}") String key,
                              @Value("${booking.verification-key:}") String bookingKey,
                              @Value("${payments.app-links.base-url:}") String appLinkBase,
                              @Value("${payments.app-links.scheme:}") String appScheme) {
        this(enabled, key, bookingKey, appLinkBase, appScheme, Clock.systemUTC());
    }

    public PaymentReturnLinks(boolean enabled, String key, String bookingKey, String appLinkBase, String appScheme, Clock clock) {
        String base = key != null && !key.isBlank() ? key.trim() : bookingKey == null ? "" : bookingKey.trim();
        this.key = base.isEmpty() ? null : new SecretKeySpec(derive(base), "AES");
        this.enabled = enabled && this.key != null;
        this.appLinkBase = trimSlash(appLinkBase);
        this.appScheme = appScheme == null ? "" : appScheme.trim().toLowerCase(Locale.ROOT);
        this.clock = clock;
    }

    public boolean enabled() { return enabled; }

    /** The URL Genie sends the browser to; the plain base URL while links are off or the base is not set. */
    public String redirectUrl(String base, Flow flow, Long refId, Long userId) {
        if (!enabled || base == null || base.isBlank() || userId == null) return base;
        return base + (base.contains("?") ? "&" : "?") + "r=" + token(flow, refId, userId);
    }

    String token(Flow flow, Long refId, Long userId) {
        long expires = clock.instant().plus(LIFETIME).getEpochSecond();
        ByteBuffer plain = ByteBuffer.allocate(1 + 1 + 8 + 8 + 8)
                .put(VERSION).put((byte) flow.ordinal()).putLong(refId == null ? 0 : refId).putLong(userId).putLong(expires);
        byte[] iv = new byte[12];
        RANDOM.nextBytes(iv);
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            c.updateAAD(AAD);
            byte[] sealed = c.doFinal(plain.array());
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(ByteBuffer.allocate(iv.length + sealed.length).put(iv).put(sealed).array());
        } catch (GeneralSecurityException e) { throw new IllegalStateException("Cannot seal return link", e); }
    }

    /** Empty for anything forged, edited, expired, malformed or made with another key. */
    public Optional<Ticket> read(String token) {
        if (key == null || token == null || token.length() < 40 || token.length() > 200) return Optional.empty();
        try {
            byte[] raw = Base64.getUrlDecoder().decode(token);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, raw, 0, 12));
            c.updateAAD(AAD);
            ByteBuffer plain = ByteBuffer.wrap(c.doFinal(raw, 12, raw.length - 12));
            if (plain.remaining() != 26 || plain.get() != VERSION) return Optional.empty();
            int flow = plain.get();
            long refId = plain.getLong(), userId = plain.getLong();
            Instant expires = Instant.ofEpochSecond(plain.getLong());
            if (flow < 0 || flow >= Flow.values().length || userId <= 0 || !clock.instant().isBefore(expires)) return Optional.empty();
            return Optional.of(new Ticket(Flow.values()[flow], refId == 0 ? null : refId, userId, expires));
        } catch (IllegalArgumentException | GeneralSecurityException e) { return Optional.empty(); }
    }

    /** Verified App Link / Universal Link that opens the app; null when no link host is configured. */
    public String appLink(Flow flow, String token) {
        return appLinkBase.isEmpty() ? null : appLinkBase + "/pay/" + flow.path() + "?r=" + token;
    }
    /** Custom-scheme link, the last resort when verified links are not set up or not honoured. */
    public String schemeLink(Flow flow, String token) {
        return appScheme.matches("[a-z][a-z0-9+.-]{1,30}") ? appScheme + "://pay/" + flow.path() + "?r=" + token : null;
    }

    private static byte[] derive(String base) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(base.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(LABEL);
        } catch (GeneralSecurityException e) { throw new IllegalStateException("Cannot derive return link key", e); }
    }
    private static String trimSlash(String v) {
        if (v == null) return "";
        String s = v.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s.startsWith("https://") ? s : "";
    }
}
