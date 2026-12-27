package com.jobhub.service.finance;

import com.jobhub.dto.job.BookingRequestsApi.Checkout;
import com.jobhub.entity.auth.User;
import com.jobhub.entity.finance.CardRegistration;
import com.jobhub.entity.finance.GenieCustomer;
import com.jobhub.exception.PaymentUnavailableException;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.payments.GenieBookingCheckout;
import com.jobhub.payments.GenieBookingCheckout.CardToken;
import com.jobhub.payments.GenieBookingCheckout.Transaction;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.finance.CardRegistrationRepository;
import com.jobhub.repository.finance.GenieCustomerRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CardRegistrationServiceTest {
    static final Instant NOW = Instant.parse("2026-12-27T10:00:00Z");
    GenieBookingCheckout genie = mock(GenieBookingCheckout.class);
    GenieCardService cards = mock(GenieCardService.class);
    CardRegistrationRepository repo = mock(CardRegistrationRepository.class);
    GenieCustomerRepository customers = mock(GenieCustomerRepository.class);
    UserRepository users = mock(UserRepository.class);
    MutableClock clock = new MutableClock(NOW);
    CardRegistrationService service = new CardRegistrationService(genie, cards, repo, customers, users, clock);
    Map<Long, CardRegistration> rows = new HashMap<>();
    List<CardToken> tokens = new ArrayList<>();

    static class MutableClock extends Clock {
        Instant now; MutableClock(Instant n) { now = n; }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId z) { return this; }
        public Instant instant() { return now; }
    }
    static CardToken card(String id, String last4, String month, String year) {
        return new CardToken(id, "VISA", "411111xxxxxx" + last4, month, year, false);
    }

    @BeforeEach void setup() {
        var u = new User(); u.setStatus("ACTIVE");
        when(users.lockById(5L)).thenReturn(Optional.of(u));
        when(genie.fundingMode()).thenReturn("GENIE");
        when(genie.returnUrl()).thenReturn("https://api.test/return");
        when(cards.customerFor(5L)).thenReturn("cust-1");
        var gc = new GenieCustomer(); gc.setGenieCustomerId("cust-1");
        when(customers.findByUserIdAndMode(5L, "GENIE")).thenReturn(Optional.of(gc));
        when(genie.cards("cust-1")).thenAnswer(i -> List.copyOf(tokens));
        when(genie.addCard(eq("cust-1"), startsWith("CARD-"), eq(5L), any()))
                .thenAnswer(i -> new Checkout("https://pay.test/tx-" + i.getArgument(3), Map.of("transactionId", "tx-" + i.getArgument(3)),
                        "PENDING", "GENIE", Checkout.REDIRECT, "https://api.test/return"));
        Answer save = new Answer();
        when(repo.saveAndFlush(any())).thenAnswer(save::save);
        when(repo.save(any())).thenAnswer(save::save);
        when(repo.lockById(any())).thenAnswer(i -> Optional.ofNullable(rows.get((Long) i.getArgument(0))));
        when(repo.findByRegistrationIdAndUserId(any(), any())).thenAnswer(i -> Optional.ofNullable(rows.get((Long) i.getArgument(0)))
                .filter(r -> r.getUserId().equals(i.getArgument(1))));
        when(repo.findByGenieTransactionId(any())).thenAnswer(i -> rows.values().stream()
                .filter(r -> i.getArgument(0).equals(r.getGenieTransactionId())).findFirst());
        when(repo.findByUserIdAndIdempotencyKey(any(), any())).thenAnswer(i -> rows.values().stream()
                .filter(r -> r.getUserId().equals(i.getArgument(0)) && i.getArgument(1).equals(r.getIdempotencyKey())).findFirst());
        when(repo.findFirstByUserIdAndStatusAndExpiresAtAfterOrderByRegistrationIdDesc(any(), any(), any())).thenAnswer(i -> rows.values().stream()
                .filter(r -> r.getUserId().equals(i.getArgument(0)) && r.getStatus().equals(i.getArgument(1))
                        && r.getExpiresAt().isAfter(i.getArgument(2))).findFirst());
    }
    class Answer {
        long next = 1;
        CardRegistration save(org.mockito.invocation.InvocationOnMock i) {
            CardRegistration r = i.getArgument(0);
            if (r.getRegistrationId() == null) r.setRegistrationId(next++);
            rows.put(r.getRegistrationId(), r); return r;
        }
    }
    void genieSays(String tx, String state) {
        when(genie.fetch(tx)).thenReturn(new Transaction(tx, state, 100L, "LKR", null, null, null, null));
    }

    @Test void startRecordsRegistrationAndReturnsIdWithOriginalCheckoutFields() {
        tokens.add(card("old", "1111", "12", "2030"));
        var c = service.start(5L, null);
        assertThat(c.registrationId()).isEqualTo(1L);
        assertThat(c.actionUrl()).isEqualTo("https://pay.test/tx-1"); assertThat(c.launchMode()).isEqualTo("REDIRECT");
        assertThat(c.status()).isEqualTo("PENDING"); assertThat(c.returnUrl()).isEqualTo("https://api.test/return");
        assertThat(c.expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
        var row = rows.get(1L);
        assertThat(row.getGenieTransactionId()).isEqualTo("tx-1"); assertThat(row.getKnownCardIds()).isEqualTo("old");
        verify(genie).addCard("cust-1", row.getLocalId(), 5L, 1L);
    }

    @Test void sameKeyOrAnyOpenPageDoesNotStartAnotherVerification() {
        var first = service.start(5L, "key-12345678");
        assertThat(service.start(5L, "key-12345678").registrationId()).isEqualTo(first.registrationId());
        assertThat(service.start(5L, null).actionUrl()).isEqualTo(first.actionUrl());
        assertThat(service.start(5L, "other-key-123").registrationId()).isEqualTo(first.registrationId());
        verify(genie, times(1)).addCard(any(), any(), any(), any());
        clock.now = NOW.plus(Duration.ofMinutes(16));
        assertThat(service.start(5L, null).registrationId()).isEqualTo(2L);
        assertThatThrownBy(() -> service.start(5L, "bad key!")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void confirmedNewCardSucceedsWithItsId() {
        tokens.add(card("old", "1111", "12", "2030"));
        service.start(5L, null);
        tokens.add(card("new", "2222", "01", "2031"));
        genieSays("tx-1", "CONFIRMED");
        service.genieNotification("tx-1");
        assertThat(service.status(5L, 1L)).satisfies(r -> {
            assertThat(r.status()).isEqualTo("SUCCEEDED"); assertThat(r.cardId()).isEqualTo("new"); assertThat(r.completedAt()).isEqualTo(NOW);
        });
        verify(genie, never()).removeCard(any(), any());
    }

    @Test void sameCardAgainIsRemovedAndReportedAsDuplicate() {
        tokens.add(card("old", "1111", "12", "2030"));
        service.start(5L, null);
        tokens.add(card("again", "1111", "12", "30"));
        genieSays("tx-1", "VOIDED");
        var r = service.status(5L, 1L);
        assertThat(r.status()).isEqualTo("DUPLICATE"); assertThat(r.cardId()).isEqualTo("old");
        verify(genie).removeCard("cust-1", "again");
    }

    @Test void duplicateRemovalFailureKeepsTheCardAsSucceeded() {
        tokens.add(card("old", "1111", "12", "2030"));
        service.start(5L, null);
        tokens.add(card("again", "1111", "12", "2030"));
        genieSays("tx-1", "CONFIRMED");
        doThrow(new PaymentUnavailableException("x")).when(genie).removeCard("cust-1", "again");
        var r = service.status(5L, 1L);
        assertThat(r.status()).isEqualTo("SUCCEEDED"); assertThat(r.cardId()).isEqualTo("again");
    }

    @Test void failedCancelledPendingAndExpired() {
        service.start(5L, null);
        genieSays("tx-1", "INITIATED");
        assertThat(service.status(5L, 1L).status()).isEqualTo("PENDING");
        genieSays("tx-1", "FAILED");
        assertThat(service.status(5L, 1L).status()).isEqualTo("FAILED");

        clock.now = NOW.plus(Duration.ofMinutes(20));
        service.start(5L, null);
        genieSays("tx-2", "CANCELLED");
        assertThat(service.status(5L, 2L).status()).isEqualTo("CANCELLED");

        clock.now = NOW.plus(Duration.ofMinutes(40));
        service.start(5L, null);
        genieSays("tx-3", "INITIATED");
        clock.now = NOW.plus(Duration.ofMinutes(56));
        service.settle(3L);
        assertThat(rows.get(3L).getStatus()).isEqualTo("EXPIRED");
        assertThat(rows.get(3L).getCheckoutUrl()).isNull();
    }

    @Test void genieUnavailableLeavesPendingAndOtherUsersGet404() {
        service.start(5L, null);
        when(genie.fetch("tx-1")).thenThrow(new PaymentUnavailableException("down"));
        assertThat(service.status(5L, 1L).status()).isEqualTo("PENDING");
        assertThatThrownBy(() -> service.status(6L, 1L)).isInstanceOf(ResourceNotFoundException.class);
        assertThat(service.handles("tx-1")).isTrue(); assertThat(service.handles("tx-9")).isFalse();
    }

    @Test void sameCardComparesBrandLast4AndExpiry() {
        assertThat(CardRegistrationService.sameCard(card("a", "1111", "1", "2030"), card("b", "1111", "01", "30"))).isTrue();
        assertThat(CardRegistrationService.sameCard(card("a", "1111", "1", "2030"), card("b", "1111", "02", "2030"))).isFalse();
        assertThat(CardRegistrationService.sameCard(card("a", "1111", "1", "2030"), card("b", "9999", "1", "2030"))).isFalse();
    }
}
