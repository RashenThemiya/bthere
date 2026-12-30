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
    /** Genie's minimum transaction amount (now LKR 10); an add-card page never charges it. */
    static final long ADD_CARD_CENTS = 1000; // LKR 10.00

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
    /** Where the Genie page sends the browser when it is done. */
    public String returnUrl() { return redirectUrl; }

    private PaymentReturnLinks returnLinks;
    /** Optional: with return links on, each transaction gets its own {@link #returnUrl()}?r=... link. */
    @Autowired(required = false)
    void setReturnLinks(PaymentReturnLinks returnLinks) { this.returnLinks = returnLinks; }
    private String redirect(PaymentReturnLinks.Flow flow, Long refId, Long userId) {
        return returnLinks == null ? redirectUrl : returnLinks.redirectUrl(redirectUrl, flow, refId, userId);
    }
    public void requireReady() {
        if (!configured() || !selected())
            throw new PaymentUnavailableException("Genie booking checkout is not configured and selected");
    }
    /** Frozen on the order before checkout; do not infer past funding from today's configuration. */
    public String fundingMode() { return sandbox ? FundingModes.GENIE_SANDBOX : FundingModes.GENIE; }

    public Checkout checkout(BookingRequest request, Job job) { return checkout(request, job, null, false); }

    /**
     * Hosted payment page for a booking. With a Genie customer and saveCard, Genie also stores the card on that
     * customer (card-on-file) once the payment succeeds.
     */
    public Checkout checkout(BookingRequest request, Job job, String genieCustomerId, boolean saveCard) {
        requireReady();
        long cents = bookingCents(job);
        Tokenization tokenize = genieCustomerId != null && saveCard ? Tokenization.SAVE : null;
        var created = create(new CreateTransaction(cents, "LKR", request.getPaymentOrderId(), "BOOKING-" + request.getRequestId(),
                redirect(PaymentReturnLinks.Flow.BOOKING, request.getRequestId(), request.getUserId()), webhookUrl, expiry(Instant.now()), genieCustomerId, tokenize, null), request.getPaymentOrderId(), cents);
        return new Checkout(created.url(), Map.of("transactionId", created.id()), "PAYMENT_PENDING",
                PROVIDER, Checkout.REDIRECT, redirectUrl);
    }

    /** Genie page that only stores a card (no charge). Genie requires an amount of at least LKR 0.30 even here. */
    public Checkout addCard(String genieCustomerId, String localId) { return addCard(genieCustomerId, localId, null); }

    public Checkout addCard(String genieCustomerId, String localId, Long userId) { return addCard(genieCustomerId, localId, userId, null); }

    /** registrationId goes into the return link so the app can open that registration. */
    public Checkout addCard(String genieCustomerId, String localId, Long userId, Long registrationId) {
        requireReady();
        var created = create(new CreateTransaction(ADD_CARD_CENTS, "LKR", localId, null,
                redirect(PaymentReturnLinks.Flow.ADD_CARD, registrationId, userId), webhookUrl,
                expiry(Instant.now()), genieCustomerId, Tokenization.SAVE, Boolean.TRUE), localId, ADD_CARD_CENTS);
        return new Checkout(created.url(), Map.of("transactionId", created.id()), "PENDING", PROVIDER, Checkout.REDIRECT, redirectUrl);
    }

    /**
     * Creates the booking transaction for a saved card and charges the card. Returns the created transaction id
     * even when the charge call fails, so the caller can keep the order open and read the real outcome later.
     */
    public SavedCardCharge chargeSavedCard(BookingRequest request, Job job, String genieCustomerId, String tokenId, String payerIp) {
        return chargeSaved(request.getPaymentOrderId(), "BOOKING-" + request.getRequestId(), bookingCents(job),
                genieCustomerId, tokenId, payerIp,
                redirect(PaymentReturnLinks.Flow.BOOKING_SAVED_CARD, request.getRequestId(), request.getUserId()));
    }

    /**
     * Hosted payment page for a wallet top-up. With a Genie customer and saveCard, Genie also stores the card once
     * the payment succeeds. The transaction expires after {@link #CHECKOUT_LIFETIME}.
     */
    public Transaction topupCheckout(String localId, String reference, BigDecimal amount, String genieCustomerId, boolean saveCard) {
        return topupCheckout(localId, reference, amount, genieCustomerId, saveCard, null, null);
    }

    public Transaction topupCheckout(String localId, String reference, BigDecimal amount, String genieCustomerId, boolean saveCard,
                                     Long intentId, Long userId) {
        requireReady();
        long cents = cents(amount);
        Tokenization tokenize = genieCustomerId != null && saveCard ? Tokenization.SAVE : null;
        return create(new CreateTransaction(cents, "LKR", localId, reference,
                redirect(PaymentReturnLinks.Flow.TOPUP, intentId, userId), webhookUrl,
                expiry(Instant.now()), genieCustomerId, tokenize, null), localId, cents);
    }

    /** Wallet top-up charged to a saved card; same contract as {@link #chargeSavedCard}. */
    public SavedCardCharge chargeSavedTopup(String localId, String reference, BigDecimal amount, String genieCustomerId,
                                            String tokenId, String payerIp) {
        return chargeSavedTopup(localId, reference, amount, genieCustomerId, tokenId, payerIp, null, null);
    }

    public SavedCardCharge chargeSavedTopup(String localId, String reference, BigDecimal amount, String genieCustomerId,
                                            String tokenId, String payerIp, Long intentId, Long userId) {
        return chargeSaved(localId, reference, cents(amount), genieCustomerId, tokenId, payerIp,
                redirect(PaymentReturnLinks.Flow.TOPUP_SAVED_CARD, intentId, userId));
    }

    private SavedCardCharge chargeSaved(String localId, String reference, long cents, String genieCustomerId,
                                        String tokenId, String payerIp, String returnTo) {
        requireReady();
        var created = create(new CreateTransaction(cents, "LKR", localId, reference,
                returnTo, webhookUrl, expiry(Instant.now()), genieCustomerId, null, null), localId, cents);
        try {
            var charged = client.post().uri(api() + "/public-customers/charge")
                    .header(HttpHeaders.AUTHORIZATION, apiKey).contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(new ChargeToken(genieCustomerId, created.id(), tokenId, payerIp))
                    .retrieve().body(Transaction.class);
            return new SavedCardCharge(created.id(), charged);
        } catch (RestClientException e) {
            log.warn("Genie saved-card charge failed for order {}: {}", localId, e.getMessage());
            return new SavedCardCharge(created.id(), null);
        }
    }

    /** Genie amounts are LKR cents. */
    public static long cents(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) throw new IllegalArgumentException("A positive LKR amount is required");
        try { return amount.setScale(2, RoundingMode.UNNECESSARY).movePointRight(2).longValueExact(); }
        catch (ArithmeticException e) { throw new IllegalArgumentException("Amount has too many fractional digits"); }
    }

    public String createCustomer(String name, String email, String externalId) {
        requireReady();
        try {
            var created = client.post().uri(api() + "/public-customers/")
                    .header(HttpHeaders.AUTHORIZATION, apiKey).contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON).body(new CreateCustomer(name, email, email, externalId))
                    .retrieve().body(Customer.class);
            if (created == null || blank(created.id())) throw new PaymentUnavailableException("Genie returned no customer");
            return created.id();
        } catch (RestClientException e) {
            log.warn("Genie customer create failed for {}: {}", externalId, e.getMessage());
            throw new PaymentUnavailableException("Saved cards are not available right now; please try again");
        }
    }

    /** Saved cards of a Genie customer, deleted ones left out. */
    public java.util.List<CardToken> cards(String genieCustomerId) {
        if (apiKey.isBlank()) throw new PaymentUnavailableException("Genie is not configured");
        requireId(genieCustomerId);
        try {
            var page = client.get().uri(api() + "/public-customers/{id}/tokens", genieCustomerId)
                    .header(HttpHeaders.AUTHORIZATION, apiKey).accept(MediaType.APPLICATION_JSON)
                    .retrieve().body(TokenPage.class);
            if (page == null || page.items() == null) return java.util.List.of();
            return page.items().stream().filter(t -> t != null && !blank(t.id()) && !Boolean.TRUE.equals(t.deleted())).toList();
        } catch (RestClientException e) {
            log.warn("Genie card list failed: {}", e.getMessage());
            throw new PaymentUnavailableException("Saved cards could not be loaded; please try again");
        }
    }

    public void removeCard(String genieCustomerId, String tokenId) {
        if (apiKey.isBlank()) throw new PaymentUnavailableException("Genie is not configured");
        requireId(genieCustomerId); requireId(tokenId);
        try {
            client.delete().uri(api() + "/public-customers/{c}/tokens/{t}", genieCustomerId, tokenId)
                    .header(HttpHeaders.AUTHORIZATION, apiKey).retrieve().toBodilessEntity();
        } catch (RestClientException e) {
            log.warn("Genie card delete failed: {}", e.getMessage());
            throw new PaymentUnavailableException("The card could not be removed; please try again");
        }
    }

    private Transaction create(CreateTransaction body, String localId, long cents) {
        Transaction created;
        try {
            created = client.post().uri(api() + "/public/v2/transactions")
                    .header(HttpHeaders.AUTHORIZATION, apiKey).contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON).body(body).retrieve().body(Transaction.class);
        } catch (RestClientException e) {
            log.warn("Genie transaction create failed for order {}: {}", localId, e.getMessage());
            throw new PaymentUnavailableException("Card payment could not be started; please try again");
        }
        if (created == null || blank(created.id()) || blank(created.url()) || !localId.equals(created.localId())
                || created.amount() == null || created.amount() != cents)
            throw new PaymentUnavailableException("Card payment could not be started; please try again");
        return created;
    }
    private static long bookingCents(Job job) {
        if (!"LKR".equals(job.getCurrencyCode()) || job.getExpectedAmount() == null || job.getExpectedAmount().signum() <= 0)
            throw new IllegalArgumentException("A positive LKR card price is required");
        return job.getExpectedAmount().setScale(2, RoundingMode.UNNECESSARY).movePointRight(2).longValueExact();
    }
    /** When a checkout created now stops accepting payment. */
    public static Instant expiresAt(Instant now) { return now.plus(CHECKOUT_LIFETIME); }
    private static void requireId(String id) {
        if (blank(id) || !id.matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalArgumentException("Invalid Genie id");
    }

    /** Source of truth for a transaction. Works while checkout is switched off, so open payments still settle. */
    public Transaction fetch(String transactionId) {
        if (apiKey.isBlank()) throw new PaymentUnavailableException("Genie verification is not configured");
        requireId(transactionId);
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

    /** Card-on-file settings Genie accepts: ad-hoc, customer-present payments. */
    record Tokenization(boolean tokenize, String paymentType, String recurringFrequency) {
        static final Tokenization SAVE = new Tokenization(true, "UNSCHEDULED", "UNSCHEDULED");
    }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record CreateTransaction(long amount, String currency, String localId, String customerReference,
                             String redirectUrl, String webhook, String expires, String customerId,
                             Tokenization tokenizationDetails, Boolean addCardToVault) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ChargeToken(String customerId, String transactionId, String tokenId, String payerIpAddress) {}
    record CreateCustomer(String name, String email, String billingEmail, String externalId) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Customer(String id) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    record TokenPage(java.util.List<CardToken> items) {}
    /** A saved card at Genie. paddedCardNumber is masked, for example 512345xxxxxx0008. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CardToken(String id, String brand, String paddedCardNumber, String tokenExpiryMonth,
                            String tokenExpiryYear, Boolean deleted) {
        public String last4() {
            if (paddedCardNumber == null) return null;
            String digits = paddedCardNumber.replaceAll("[^0-9]", "");
            return digits.length() >= 4 ? digits.substring(digits.length() - 4) : null;
        }
    }
    /** charged is null when the charge call itself failed; read the transaction to learn the outcome. */
    public record SavedCardCharge(String transactionId, Transaction charged) {}

    /** The fields this server reads; Genie returns many more. Amount is in cents. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Transaction(String id, String state, Long amount, String currency, String localId, String url,
                              String provider, String providerBrandName) {
        public BigDecimal amountDecimal() { return amount == null ? null : BigDecimal.valueOf(amount, 2); }
    }
}
