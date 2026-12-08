package com.jobhub.payments;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.jobhub.dto.job.BookingRequestsApi.Checkout;
import com.jobhub.entity.job.BookingRequest;
import com.jobhub.entity.job.Job;
import com.jobhub.exception.PaymentUnavailableException;
import com.jobhub.repository.finance.PaymentGatewaySettingsRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;

/**
 * Genie Business (Dialog Pay) hosted checkout. The server creates a transaction and the app opens its payment page.
 * A payment counts only after this server reads the transaction from Genie; webhook bodies are never trusted.
 */
@Component
public class GenieBookingCheckout {
    private static final Logger log = LoggerFactory.getLogger(GenieBookingCheckout.class);
    public static final String PROVIDER = "GENIE";
    static final String LIVE_API = "https://api.geniebiz.lk", SANDBOX_API = "https://api.uat.geniebiz.lk";
    /** Matches the booking flow: an unpaid checkout moves to reconciliation after 15 minutes. */
    static final Duration CHECKOUT_LIFETIME = Duration.ofMinutes(15);

    private final PaymentGatewaySettingsRepository settings;
    private final boolean enabled, sandbox;
    private final String apiKey, webhookUrl, redirectUrl;
    private final RestClient client;

    @Autowired
    public GenieBookingCheckout(PaymentGatewaySettingsRepository settings, RestClient.Builder builder,
            @Value("${booking.genie.enabled:false}") boolean enabled,
            @Value("${booking.genie.sandbox:true}") boolean sandbox,
            @Value("${booking.genie.api-key:}") String apiKey,
            @Value("${booking.genie.webhook-url:}") String webhookUrl,
            @Value("${booking.genie.redirect-url:}") String redirectUrl) {
        this(settings, builder.requestFactory(timeouts()).build(), enabled, sandbox, apiKey, webhookUrl, redirectUrl);
    }

    GenieBookingCheckout(PaymentGatewaySettingsRepository settings, RestClient client, boolean enabled, boolean sandbox,
                         String apiKey, String webhookUrl, String redirectUrl) {
        this.settings = settings; this.enabled = enabled; this.sandbox = sandbox;
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.webhookUrl = webhookUrl == null ? "" : webhookUrl.trim();
        this.redirectUrl = redirectUrl == null ? "" : redirectUrl.trim();
        this.client = client;
    }

    private static JdkClientHttpRequestFactory timeouts() {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        factory.setReadTimeout(Duration.ofSeconds(15));
        return factory;
    }

    /** Admin chose GENIE in payment gateway settings. */
    public boolean selected() {
        return settings.findById(1L).filter(s -> PROVIDER.equals(s.getProvider())).isPresent();
    }
    /** Server settings are complete (independent of the admin selection). */
    public boolean configured() {
        return enabled && !apiKey.isBlank() && webhookUrl.startsWith("https://") && redirectUrl.startsWith("https://");
    }
    public boolean sandbox() { return sandbox; }
    public void requireReady() {
        if (!configured() || !selected())
            throw new PaymentUnavailableException("Genie booking checkout is not configured and selected");
    }
    /** Frozen on the order before checkout; do not infer past funding from today's configuration. */
    public String fundingMode() { return sandbox ? FundingModes.GENIE_SANDBOX : FundingModes.GENIE; }

    public Checkout checkout(BookingRequest request, Job job) {
        requireReady();
        if (!"LKR".equals(job.getCurrencyCode()) || job.getExpectedAmount() == null || job.getExpectedAmount().signum() <= 0)
            throw new IllegalArgumentException("A positive LKR card price is required");
        long cents = job.getExpectedAmount().setScale(2, RoundingMode.UNNECESSARY).movePointRight(2).longValueExact();
        var body = new CreateTransaction(cents, "LKR", request.getPaymentOrderId(), "BOOKING-" + request.getRequestId(),
                redirectUrl, webhookUrl, expiry(Instant.now()));
        Transaction created;
        try {
            created = client.post().uri(api() + "/public/v2/transactions")
                    .header(HttpHeaders.AUTHORIZATION, apiKey).contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON).body(body).retrieve().body(Transaction.class);
        } catch (RestClientException e) {
            log.warn("Genie transaction create failed for order {}: {}", request.getPaymentOrderId(), e.getMessage());
            throw new PaymentUnavailableException("Card payment could not be started; please try again");
        }
        if (created == null || blank(created.id()) || blank(created.url()) || !request.getPaymentOrderId().equals(created.localId())
                || created.amount() == null || created.amount() != cents)
            throw new PaymentUnavailableException("Card payment could not be started; please try again");
        return new Checkout(created.url(), Map.of("transactionId", created.id()), "PAYMENT_PENDING",
                PROVIDER, Checkout.REDIRECT, redirectUrl);
    }

    /** Source of truth for a transaction. Works while checkout is switched off, so open payments still settle. */
    public Transaction fetch(String transactionId) {
        if (apiKey.isBlank()) throw new PaymentUnavailableException("Genie verification is not configured");
        if (blank(transactionId) || !transactionId.matches("[A-Za-z0-9_-]{1,64}"))
            throw new IllegalArgumentException("Invalid Genie transaction id");
        try {
            var tx = client.get().uri(api() + "/public/transactions/{id}", transactionId)
                    .header(HttpHeaders.AUTHORIZATION, apiKey).accept(MediaType.APPLICATION_JSON)
                    .retrieve().body(Transaction.class);
            if (tx == null || !transactionId.equals(tx.id())) throw new PaymentUnavailableException("Genie returned no transaction");
            return tx;
        } catch (RestClientException e) {
            log.warn("Genie transaction read failed for {}: {}", transactionId, e.getMessage());
            throw new PaymentUnavailableException("Genie transaction could not be read");
        }
    }

    /** Header check from the Genie docs: hex SHA-256 of nonce + timestamp + API key. */
    public boolean signatureValid(String nonce, String timestamp, String signature) {
        if (apiKey.isBlank() || blank(nonce) || blank(timestamp) || blank(signature)) return false;
        String expected = sha256Hex(nonce + timestamp + apiKey);
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                signature.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
    }

    /**
     * Maps a Genie state to the shared notice codes: 2 paid, 0 pending, -1 cancelled, -2 failed, -3 reversed.
     * Refund states return null: refunds are separate Genie transactions and the original stays CONFIRMED.
     */
    public static String statusCode(String state) {
        if (state == null) return null;
        return switch (state) {
            case "CONFIRMED" -> "2";
            case "INITIATED", "QR_CODE_GENERATED", "AUTHORIZED" -> "0";
            case "CANCELLED" -> "-1";
            case "FAILED" -> "-2";
            case "VOIDED" -> "-3";
            default -> null;
        };
    }

    /** ISO time in milliseconds: Genie allows at most 24 characters. */
    static String expiry(Instant now) {
        return java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(java.time.ZoneOffset.UTC)
                .format(now.plus(CHECKOUT_LIFETIME));
    }
    private String api() { return sandbox ? SANDBOX_API : LIVE_API; }
    private static boolean blank(String s) { return s == null || s.isBlank(); }
    static String sha256Hex(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record CreateTransaction(long amount, String currency, String localId, String customerReference,
                             String redirectUrl, String webhook, String expires) {}

    /** The fields this server reads; Genie returns many more. Amount is in cents. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Transaction(String id, String state, Long amount, String currency, String localId, String url,
                              String provider, String providerBrandName) {
        public BigDecimal amountDecimal() { return amount == null ? null : BigDecimal.valueOf(amount, 2); }
    }
}
