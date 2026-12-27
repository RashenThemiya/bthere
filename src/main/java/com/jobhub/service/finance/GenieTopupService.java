package com.jobhub.service.finance;

import com.jobhub.dto.customer.GatewayApi.Intent;
import com.jobhub.dto.customer.WalletApi.Topup;
import com.jobhub.dto.job.BookingRequestsApi.Checkout;
import com.jobhub.entity.finance.GatewayIntent;
import com.jobhub.exception.ConflictException;
import com.jobhub.exception.InvalidFieldsException;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.payments.FundingModes;
import com.jobhub.payments.GenieBookingCheckout;
import com.jobhub.payments.GenieBookingCheckout.Transaction;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.finance.GatewayIntentRepository;
import com.jobhub.service.audit.AuditService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Wallet top-ups (customers and providers) paid on Genie Business: on Genie's page or with a saved card. The wallet
 * is credited only after this server reads the transaction from Genie (webhook, refresh or the expiry sweep).
 * See docs/WALLET_TOPUPS_API.md.
 */
@Service
public class GenieTopupService {
    private static final Logger log = LoggerFactory.getLogger(GenieTopupService.class);
    public static final String PROVIDER = GenieBookingCheckout.PROVIDER;
    /** A page that expired this long ago without a final Genie state counts as abandoned. */
    static final Duration EXPIRY_GRACE = Duration.ofMinutes(5);

    private final GenieBookingCheckout genie;
    private final GenieCardService cards;
    private final GatewayIntentRepository intents;
    private final UserRepository users;
    private final WalletService wallets;
    private final AuditService audit;
    private final BigDecimal minimum, maximum;

    public GenieTopupService(GenieBookingCheckout genie, GenieCardService cards, GatewayIntentRepository intents,
                             UserRepository users, WalletService wallets, AuditService audit,
                             @Value("${wallet.topups.minimum:100}") BigDecimal minimum,
                             @Value("${wallet.topups.maximum:100000}") BigDecimal maximum) {
        this.genie = genie; this.cards = cards; this.intents = intents; this.users = users; this.wallets = wallets;
        this.audit = audit; this.minimum = minimum; this.maximum = maximum;
    }

    /** Genie is the selected, configured gateway: top-ups go through it. */
    public boolean available() { return genie.selected() && genie.configured(); }

    @Transactional
    public Intent start(Long userId, String currency, Topup input, String key, String payerIp) {
        genie.requireReady();
        currency = WalletService.currency(currency);
        BigDecimal amount = WalletService.money(input.amount(), currency);
        if (amount.compareTo(minimum) < 0 || amount.compareTo(maximum) > 0)
            throw new InvalidFieldsException("Top-up amount is out of range", "TOPUP_AMOUNT_OUT_OF_RANGE", Map.of("amount",
                    "Top up between " + currency + " " + minimum.toPlainString() + " and " + currency + " " + maximum.toPlainString()));
        if (input.methodId() != null)
            throw new IllegalArgumentException("methodId is for the mock gateway; use cardId for a saved card");
        if (key == null || key.isBlank() || key.length() > 100)
            throw new IllegalArgumentException("Idempotency-Key is required, maximum 100 characters");
        boolean save = Boolean.TRUE.equals(input.saveCard());
        String cardId = input.cardId();
        if (cardId != null && save) throw new IllegalArgumentException("saveCard is only for a new card");
        lockUser(userId);

        String requestKey = hash("CLIENT:" + key);
        String fingerprint = hash("TOPUP:" + currency + ":" + amount.toPlainString() + ":" + cardId + ":" + save);
        var previous = intents.findByUserIdAndProviderAndRequestKey(userId, PROVIDER, requestKey);
        if (previous.isPresent()) {
            if (!fingerprint.equals(previous.get().getRequestHash()))
                throw new ConflictException("Idempotency key was used for a different request");
            return view(previous.get(), false);
        }
        requireFundable(userId, currency);
        String customer = cardId != null ? cards.ownerOf(userId, cardId) : save ? cards.customerFor(userId) : null;

        var i = new GatewayIntent();
        i.setUserId(userId); i.setProvider(PROVIDER); i.setRequestKey(requestKey); i.setRequestHash(fingerprint);
        i.setPurpose("TOPUP"); i.setCurrencyCode(currency); i.setAmount(amount); i.setStatus("PENDING");
        i.setFundingMode(genie.fundingMode()); i.setExpiresAt(GenieBookingCheckout.expiresAt(Instant.now()));
        i = intents.save(i);
        String localId = localId(i.getIntentId());
        String reference = "TOPUP-" + i.getIntentId();
        if (cardId == null) {
            var tx = genie.topupCheckout(localId, reference, amount, customer, save, i.getIntentId(), userId);
            i.setExternalId(tx.id()); i.setCheckoutUrl(tx.url());
            return view(intents.save(i), false);
        }
        var charge = genie.chargeSavedTopup(localId, reference, amount, customer, cardId, payerIp, i.getIntentId(), userId);
        i.setExternalId(charge.transactionId());
        Transaction tx = charge.charged();
        // The bank may ask for the customer (for example an OTP): then the page is opened like a new-card payment.
        if (tx != null && tx.url() != null && "0".equals(GenieBookingCheckout.statusCode(tx.state()))) i.setCheckoutUrl(tx.url());
        i = intents.save(i);
        if (tx != null && charge.transactionId().equals(tx.id())) apply(i, tx);
        else {
            try { apply(i, genie.fetch(charge.transactionId())); }
            catch (RuntimeException e) { log.warn("Genie top-up {} outcome not read yet: {}", i.getIntentId(), e.getMessage()); }
        }
        return view(i, i.getCheckoutUrl() == null);
    }

    /** The app came back from the Genie page: read the outcome now instead of waiting for the webhook. */
    @Transactional
    public Intent refresh(Long userId, Long intentId) {
        lockUser(userId);
        var i = intents.lockOwned(intentId, userId).filter(x -> PROVIDER.equals(x.getProvider()) && "TOPUP".equals(x.getPurpose()))
                .orElseThrow(() -> new ResourceNotFoundException("Payment intent not found"));
        if ("PENDING".equals(i.getStatus()) && i.getExternalId() != null) apply(i, genie.fetch(i.getExternalId()));
        return view(i, false);
    }

    /** True when this Genie transaction is a wallet top-up of this server. */
    public boolean handles(String transactionId) {
        return transactionId != null && intents.findFirstByProviderAndExternalId(PROVIDER, transactionId).isPresent();
    }

    /** Genie webhook for a top-up: the transaction is read from Genie, never taken from the webhook body. */
    @Transactional
    public void genieNotification(String transactionId) {
        var peek = intents.findFirstByProviderAndExternalId(PROVIDER, transactionId)
                .orElseThrow(() -> new ResourceNotFoundException("Top-up not found"));
        settle(peek.getUserId(), peek.getIntentId());
    }

    /** Pending top-ups whose page has expired, for the sweep. */
    public List<Long> expired(int limit) {
        return intents.findPendingExpiredBefore(PROVIDER, Instant.now().minus(EXPIRY_GRACE), PageRequest.of(0, limit));
    }

    /** Sweep entry point: one expired pending top-up. */
    @Transactional
    public void settle(Long intentId) {
        var peek = intents.findById(intentId).orElseThrow(() -> new ResourceNotFoundException("Top-up not found"));
        settle(peek.getUserId(), intentId);
    }

    /** Reads one pending top-up from Genie and applies the outcome; an abandoned page becomes FAILED. */
    @Transactional
    public void settle(Long userId, Long intentId) {
        lockUser(userId);
        var i = intents.lockOwned(intentId, userId).filter(x -> PROVIDER.equals(x.getProvider()) && "TOPUP".equals(x.getPurpose()))
                .orElseThrow(() -> new ResourceNotFoundException("Top-up not found"));
        if (i.getExternalId() == null) {
            if ("PENDING".equals(i.getStatus())) { i.setStatus("FAILED"); intents.save(i); }
            return;
        }
        apply(i, genie.fetch(i.getExternalId()));
    }

    /** Applies a Genie transaction read from Genie. The caller holds the user and intent locks. */
    void apply(GatewayIntent i, Transaction tx) {
        if (tx == null || !tx.id().equals(i.getExternalId()) || tx.localId() == null || !tx.localId().startsWith(localPrefix(i.getIntentId()))
                || !"LKR".equals(tx.currency()) || tx.amountDecimal() == null || tx.amountDecimal().compareTo(i.getAmount()) != 0) {
            log.warn("Genie transaction does not match top-up {}; ignored", i.getIntentId());
            return;
        }
        String code = GenieBookingCheckout.statusCode(tx.state());
        String mode = i.getFundingMode();
        // A confirmed payment is credited even after a FAILED mark: the money was taken, so it must reach the wallet.
        if ("2".equals(code) && ("PENDING".equals(i.getStatus()) || "FAILED".equals(i.getStatus()))) {
            try {
                wallets.cardTopup(i.getUserId(), i.getCurrencyCode(), i.getAmount(), i.getIntentId(), mode, tx.id());
            } catch (ConflictException e) {
                // Paid at Genie but the wallet cannot take it now (frozen, or other-environment money): stays PENDING
                // for finance; a later refresh or the sweep retries.
                log.warn("Genie top-up {} paid but not credited: {}", i.getIntentId(), e.getMessage());
                audit.record(null, "WALLET_TOPUP_CREDIT_BLOCKED", "GATEWAY_INTENT", i.getIntentId(), null,
                        Map.of("reason", e.getMessage(), "transactionId", tx.id()));
                return;
            }
            i.setStatus("SUCCEEDED"); i.setCheckoutUrl(null); intents.save(i);
        } else if (("-1".equals(code) || "-2".equals(code)) && "PENDING".equals(i.getStatus())) {
            i.setStatus("FAILED"); i.setCheckoutUrl(null); intents.save(i);
        } else if ("-3".equals(code) && "SUCCEEDED".equals(i.getStatus())) {
            if (wallets.reverseCardTopup(i.getUserId(), i.getCurrencyCode(), i.getAmount(), i.getIntentId(), mode, tx.id())) {
                i.setStatus("REFUNDED"); intents.save(i);
            }
        } else if ("-3".equals(code) && "PENDING".equals(i.getStatus())) {
            i.setStatus("FAILED"); i.setCheckoutUrl(null); intents.save(i);
        } else if ("PENDING".equals(i.getStatus()) && !"AUTHORIZED".equals(tx.state()) && i.getExpiresAt() != null
                && Instant.now().isAfter(i.getExpiresAt().plus(EXPIRY_GRACE))) {
            // Page expired unpaid (Genie leaves it INITIATED or marks it expired).
            i.setStatus("FAILED"); i.setCheckoutUrl(null); intents.save(i);
        }
    }

    /** Response with the Genie page while it can still be paid; NONE right after a saved-card charge. */
    public Intent view(GatewayIntent i, boolean charged) {
        return new Intent(i.getIntentId(), i.getPurpose(), i.getCurrencyCode(), i.getAmount(), i.getJobId(), i.getMethodId(),
                i.getStatus(), i.getProvider(), checkout(i, genie.returnUrl(), charged));
    }

    static Checkout checkout(GatewayIntent i, String returnUrl, boolean charged) {
        if (!PROVIDER.equals(i.getProvider()) || i.getExternalId() == null) return null;
        Map<String, String> fields = Map.of("transactionId", i.getExternalId());
        boolean open = "PENDING".equals(i.getStatus()) && i.getCheckoutUrl() != null
                && (i.getExpiresAt() == null || Instant.now().isBefore(i.getExpiresAt()));
        if (open) return new Checkout(i.getCheckoutUrl(), fields, i.getStatus(), PROVIDER, Checkout.REDIRECT, returnUrl);
        return charged ? new Checkout(null, fields, i.getStatus(), PROVIDER, Checkout.NONE, null) : null;
    }

    /**
     * Money of another environment cannot share the wallet (for example sandbox money with live), and a frozen
     * wallet cannot receive money: refused before anything is charged.
     */
    private void requireFundable(Long userId, String currency) {
        var balance = wallets.list(userId).stream().filter(b -> currency.equals(b.currencyCode())).findFirst().orElse(null);
        if (balance == null) return;
        if (!"ACTIVE".equals(balance.status())) throw new ConflictException("Wallet is not active", "WALLET_NOT_ACTIVE");
        boolean funded = signum(balance.available()) != 0 || signum(balance.reserved()) != 0 || signum(balance.pending()) != 0;
        if (funded && !FundingModes.sameEnvironment(genie.fundingMode(), balance.fundingMode()))
            throw new ConflictException("This wallet holds test money and cannot be topped up with a real card", "WALLET_FUNDING_MISMATCH");
    }

    private void lockUser(Long id) {
        users.lockById(id).filter(u -> "ACTIVE".equals(u.getStatus())).orElseThrow(() -> new ConflictException("Inactive account"));
    }
    private static int signum(BigDecimal v) { return v == null ? 0 : v.signum(); }
    static String localPrefix(Long intentId) { return "TOPUP-" + intentId + "-"; }
    /** Unique per attempt: dev and staging share the Genie sandbox and both count intents from 1. */
    private static String localId(Long intentId) {
        return localPrefix(intentId) + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }
    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
}
