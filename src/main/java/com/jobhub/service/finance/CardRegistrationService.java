package com.jobhub.service.finance;

import com.jobhub.dto.customer.SavedCardsApi.AddCardCheckout;
import com.jobhub.dto.customer.SavedCardsApi.Registration;
import com.jobhub.dto.job.BookingRequestsApi.Checkout;
import com.jobhub.entity.finance.CardRegistration;
import com.jobhub.entity.finance.GenieCustomer;
import com.jobhub.exception.ConflictException;
import com.jobhub.exception.PaymentUnavailableException;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.payments.GenieBookingCheckout;
import com.jobhub.payments.GenieBookingCheckout.CardToken;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.finance.CardRegistrationRepository;
import com.jobhub.repository.finance.GenieCustomerRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Instant;
import java.util.*;

/**
 * Standalone add-card registrations. Each Genie add-card page is recorded, so the app gets a registration id and a status,
 * a repeat tap (same Idempotency-Key, or any tap while one page is open) reuses the open page instead of starting another
 * LKR 1.00 transaction, and a card that is already saved is removed again and reported as DUPLICATE.
 * The outcome is always read from Genie (webhook, status read or sweep), never from the browser return.
 */
@Service
public class CardRegistrationService {
    private static final Logger log = LoggerFactory.getLogger(CardRegistrationService.class);
    static final String KEY_PATTERN = "[A-Za-z0-9_.:-]{8,100}";

    private final GenieBookingCheckout genie;
    private final GenieCardService cards;
    private final CardRegistrationRepository registrations;
    private final GenieCustomerRepository genieCustomers;
    private final UserRepository users;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public CardRegistrationService(GenieBookingCheckout genie, GenieCardService cards, CardRegistrationRepository registrations,
                                   GenieCustomerRepository genieCustomers, UserRepository users) {
        this(genie, cards, registrations, genieCustomers, users, Clock.systemUTC());
    }
    CardRegistrationService(GenieBookingCheckout genie, GenieCardService cards, CardRegistrationRepository registrations,
                            GenieCustomerRepository genieCustomers, UserRepository users, Clock clock) {
        this.genie = genie; this.cards = cards; this.registrations = registrations; this.genieCustomers = genieCustomers;
        this.users = users; this.clock = clock;
    }

    @Transactional
    public AddCardCheckout start(Long userId, String idempotencyKey) {
        String key = idempotencyKey == null || idempotencyKey.isBlank() ? null : idempotencyKey.trim();
        if (key != null && !key.matches(KEY_PATTERN)) throw new IllegalArgumentException("Invalid Idempotency-Key");
        genie.requireReady();
        users.lockById(userId).filter(u -> "ACTIVE".equals(u.getStatus())).orElseThrow(() -> new ConflictException("Inactive account"));
        Instant now = clock.instant();
        if (key != null) {
            var previous = registrations.findByUserIdAndIdempotencyKey(userId, key);
            if (previous.isPresent()) return checkout(previous.get(), now);
        }
        var open = registrations.findFirstByUserIdAndStatusAndExpiresAtAfterOrderByRegistrationIdDesc(userId, CardRegistration.PENDING, now);
        if (open.isPresent()) return checkout(open.get(), now);

        String customer = cards.customerFor(userId);
        var row = new CardRegistration();
        row.setUserId(userId); row.setLocalId("CARD-" + UUID.randomUUID()); row.setFundingMode(genie.fundingMode());
        row.setIdempotencyKey(key); row.setStatus(CardRegistration.PENDING);
        row.setExpiresAt(GenieBookingCheckout.expiresAt(now));
        row.setKnownCardIds(String.join(",", genie.cards(customer).stream().map(CardToken::id).toList()));
        row = registrations.saveAndFlush(row);
        Checkout page = genie.addCard(customer, row.getLocalId(), userId, row.getRegistrationId());
        row.setGenieTransactionId(page.fields() == null ? null : page.fields().get("transactionId"));
        row.setCheckoutUrl(page.actionUrl());
        row = registrations.save(row);
        return new AddCardCheckout(page.actionUrl(), page.fields(), page.status(), page.provider(), page.launchMode(),
                page.returnUrl(), row.getRegistrationId(), row.getExpiresAt());
    }

    /** Owner only (404 otherwise). A PENDING registration is read from Genie first. */
    @Transactional
    public Registration status(Long userId, Long registrationId) {
        registrations.findByRegistrationIdAndUserId(registrationId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Card registration not found"));
        var row = registrations.lockById(registrationId).orElseThrow();
        try { settle(row); }
        catch (PaymentUnavailableException e) { log.info("Card registration {} not read from Genie: {}", registrationId, e.getMessage()); }
        return view(row);
    }

    public boolean handles(String transactionId) {
        return transactionId != null && registrations.findByGenieTransactionId(transactionId).isPresent();
    }

    /** Webhook: the body is not trusted, the transaction is read from Genie. */
    @Transactional
    public void genieNotification(String transactionId) {
        var id = registrations.findByGenieTransactionId(transactionId).orElseThrow(
                () -> new ResourceNotFoundException("Card registration not found")).getRegistrationId();
        settle(registrations.lockById(id).orElseThrow());
    }

    public List<Long> expired(int limit) { return registrations.expiredIds(clock.instant(), PageRequest.of(0, limit)); }

    /** Sweep: abandoned pages become EXPIRED once Genie shows no card. */
    @Transactional
    public void settle(Long registrationId) { registrations.lockById(registrationId).ifPresent(this::settle); }

    private void settle(CardRegistration row) {
        if (!CardRegistration.PENDING.equals(row.getStatus())) return;
        if (!row.getFundingMode().equals(genie.fundingMode())) return; // Genie environment changed; cannot read it from here
        Instant now = clock.instant();
        boolean expired = !now.isBefore(row.getExpiresAt());
        String code = row.getGenieTransactionId() == null ? null
                : GenieBookingCheckout.statusCode(genie.fetch(row.getGenieTransactionId()).state());
        if ("0".equals(code) && !expired) return;
        String customer = genieCustomers.findByUserIdAndMode(row.getUserId(), row.getFundingMode())
                .map(GenieCustomer::getGenieCustomerId).orElse(null);
        List<CardToken> tokens = customer == null ? List.of() : genie.cards(customer);
        Set<String> known = new HashSet<>(Arrays.asList(Objects.requireNonNullElse(row.getKnownCardIds(), "").split(",")));
        var added = tokens.stream().filter(t -> !known.contains(t.id())).findFirst();
        if (added.isPresent()) complete(row, customer, added.get(), tokens, known, now);
        else if ("2".equals(code)) finish(row, CardRegistration.SUCCEEDED, null, now);
        else if ("-2".equals(code)) finish(row, CardRegistration.FAILED, null, now);
        else if ("-1".equals(code) || "-3".equals(code)) finish(row, CardRegistration.CANCELLED, null, now);
        else if (expired) finish(row, CardRegistration.EXPIRED, null, now);
    }

    private void complete(CardRegistration row, String customer, CardToken added, List<CardToken> tokens, Set<String> known, Instant now) {
        var same = tokens.stream().filter(t -> known.contains(t.id()) && sameCard(t, added)).findFirst();
        if (same.isEmpty()) { finish(row, CardRegistration.SUCCEEDED, added.id(), now); return; }
        try {
            genie.removeCard(customer, added.id());
            finish(row, CardRegistration.DUPLICATE, same.get().id(), now);
        } catch (RuntimeException e) {
            log.warn("Duplicate card of registration {} not removed: {}", row.getRegistrationId(), e.getMessage());
            finish(row, CardRegistration.SUCCEEDED, added.id(), now);
        }
    }

    static boolean sameCard(CardToken a, CardToken b) {
        return a.last4() != null && Objects.equals(a.last4(), b.last4())
                && Objects.equals(norm(a.brand()), norm(b.brand()))
                && Objects.equals(norm(a.tokenExpiryMonth()), norm(b.tokenExpiryMonth()))
                && Objects.equals(norm(a.tokenExpiryYear()), norm(b.tokenExpiryYear()));
    }
    private static String norm(String v) {
        if (v == null) return null;
        String s = v.trim().toUpperCase(Locale.ROOT);
        return s.matches("\\d+") ? String.valueOf(Integer.parseInt(s) % 100) : s;
    }

    private void finish(CardRegistration row, String status, String cardId, Instant now) {
        row.setStatus(status); row.setCardId(cardId); row.setCompletedAt(now); row.setCheckoutUrl(null);
        registrations.save(row);
    }

    private AddCardCheckout checkout(CardRegistration row, Instant now) {
        boolean open = CardRegistration.PENDING.equals(row.getStatus()) && now.isBefore(row.getExpiresAt()) && row.getCheckoutUrl() != null;
        var fields = row.getGenieTransactionId() == null ? Map.<String, String>of() : Map.of("transactionId", row.getGenieTransactionId());
        return open
                ? new AddCardCheckout(row.getCheckoutUrl(), fields, "PENDING", GenieBookingCheckout.PROVIDER, Checkout.REDIRECT,
                        genie.returnUrl(), row.getRegistrationId(), row.getExpiresAt())
                : new AddCardCheckout(null, fields, row.getStatus(), GenieBookingCheckout.PROVIDER, Checkout.NONE, null,
                        row.getRegistrationId(), row.getExpiresAt());
    }

    static Registration view(CardRegistration r) {
        return new Registration(r.getRegistrationId(), r.getStatus(), r.getCardId(), r.getExpiresAt(), r.getCompletedAt());
    }
}
