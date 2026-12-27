package com.jobhub.service.finance;

import com.jobhub.dto.customer.GatewayApi.Intent;
import com.jobhub.entity.job.BookingRequest;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.payments.PaymentReturnLinks;
import com.jobhub.payments.PaymentReturnLinks.Flow;
import com.jobhub.repository.finance.GatewayIntentRepository;
import com.jobhub.repository.job.BookingRequestRepository;
import com.jobhub.service.customer.BookingRequestService;
import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.util.Optional;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PaymentReturnServiceTest {
    PaymentReturnLinks links = new PaymentReturnLinks(true, "", "booking-key", "", "", Clock.systemUTC());
    BookingRequestService bookings = mock(BookingRequestService.class);
    BookingRequestRepository requests = mock(BookingRequestRepository.class);
    GenieTopupService topups = mock(GenieTopupService.class);
    GatewayIntentRepository intents = mock(GatewayIntentRepository.class);
    PaymentReturnService service = new PaymentReturnService(links, bookings, requests, topups, intents);
    String token(Flow f, Long ref, Long user) { String u = links.redirectUrl("https://a.test/r", f, ref, user); return u.substring(u.indexOf("?r=") + 3); }

    @Test void anotherUsersTokenIs404AndTouchesNothing() {
        assertThatThrownBy(() -> service.status(6L, token(Flow.BOOKING, 7L, 5L))).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.status(5L, "bogus")).isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(bookings, requests, topups, intents);
    }

    @Test void bookingRefreshesFromGenieThenReportsServerState() {
        var r = new BookingRequest(); r.setRequestId(7L); r.setUserId(5L); r.setJobId(70L);
        r.setStatus("CONFIRMED"); r.setPaymentStatus("PAID");
        when(requests.findById(7L)).thenReturn(Optional.of(r));
        var out = service.status(5L, token(Flow.BOOKING_SAVED_CARD, 7L, 5L));
        verify(bookings).refreshPayment(5L, 7L);
        assertThat(out.status()).isEqualTo("SUCCEEDED"); assertThat(out.target()).isEqualTo("BOOKING");
        assertThat(out.flow()).isEqualTo("BOOKING_SAVED_CARD"); assertThat(out.jobId()).isEqualTo(70L);
    }

    @Test void bookingStillAnswersWhenGenieReadFails() {
        var r = new BookingRequest(); r.setRequestId(7L); r.setUserId(5L); r.setStatus("PAYMENT_PENDING"); r.setPaymentStatus("PENDING");
        when(requests.findById(7L)).thenReturn(Optional.of(r));
        when(bookings.refreshPayment(5L, 7L)).thenThrow(new com.jobhub.exception.PaymentUnavailableException("down"));
        assertThat(service.status(5L, token(Flow.BOOKING, 7L, 5L)).status()).isEqualTo("PENDING");
    }

    @Test void topupUsesTheOwnersRefresh() {
        when(topups.refresh(5L, 9L)).thenReturn(new Intent(9L, "TOPUP", "LKR", null, null, null, "FAILED"));
        var out = service.status(5L, token(Flow.TOPUP, 9L, 5L));
        assertThat(out.status()).isEqualTo("FAILED"); assertThat(out.intentId()).isEqualTo(9L); assertThat(out.target()).isEqualTo("WALLET");
    }

    @Test void addCardAsksTheAppToReloadSavedCards() {
        var out = service.status(5L, token(Flow.ADD_CARD, null, 5L));
        assertThat(out.status()).isEqualTo("UNVERIFIED"); assertThat(out.reconcile()).isEqualTo("RELOAD_SAVED_CARDS");
        verifyNoInteractions(bookings, topups);
    }

    @Test void statusMapping() {
        assertThat(PaymentReturnService.bookingStatus("CONFIRMED", "RESERVED")).isEqualTo("SUCCEEDED");
        assertThat(PaymentReturnService.bookingStatus("AWAITING_PAYMENT", "FAILED")).isEqualTo("FAILED");
        assertThat(PaymentReturnService.bookingStatus("EXPIRED", "NOT_STARTED")).isEqualTo("EXPIRED");
        assertThat(PaymentReturnService.bookingStatus("CANCELLED", null)).isEqualTo("CANCELLED");
        assertThat(PaymentReturnService.topupStatus("SUCCEEDED")).isEqualTo("SUCCEEDED");
        assertThat(PaymentReturnService.topupStatus("REFUNDED")).isEqualTo("PENDING");
    }

    @Test void addCardWithRegistrationReportsItsOutcome() {
        var regs = mock(CardRegistrationService.class);
        service.setCardRegistrations(regs);
        when(regs.status(5L, 3L)).thenReturn(new com.jobhub.dto.customer.SavedCardsApi.Registration(3L, "DUPLICATE", "old", null, null));
        var out = service.status(5L, token(Flow.ADD_CARD, 3L, 5L));
        assertThat(out.status()).isEqualTo("SUCCEEDED"); assertThat(out.cardId()).isEqualTo("old");
        assertThat(out.registrationId()).isEqualTo(3L); assertThat(out.reconcile()).isEqualTo("CARD_ALREADY_SAVED");
    }
}
