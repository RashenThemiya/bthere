package com.jobhub.service.finance;

import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.payments.PaymentReturnLinks;
import com.jobhub.repository.finance.GatewayIntentRepository;
import com.jobhub.repository.job.BookingRequestRepository;
import com.jobhub.service.customer.BookingRequestService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import java.time.Instant;
import java.util.Set;

/**
 * Outcome behind a return link, for the signed-in owner only. The state comes from this server's records after a fresh
 * read from Genie (the same refresh the app could call itself), never from the browser return. The webhook path is unchanged.
 */
@Service
public class PaymentReturnService {
    private static final Logger log = LoggerFactory.getLogger(PaymentReturnService.class);
    /** Result shown to the app. status: SUCCEEDED, PENDING, FAILED, CANCELLED, EXPIRED or UNVERIFIED (add card). */
    public record PaymentReturn(String flow, String status, String target, Long bookingRequestId, Long jobId,
                                Long intentId, String reconcile, Instant checkedAt, Long registrationId, String cardId) {}

    private final PaymentReturnLinks links;
    private final BookingRequestService bookings;
    private final BookingRequestRepository requests;
    private final GenieTopupService topups;
    private final GatewayIntentRepository intents;
    private CardRegistrationService cardRegistrations;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCardRegistrations(CardRegistrationService cardRegistrations) { this.cardRegistrations = cardRegistrations; }

    public PaymentReturnService(PaymentReturnLinks links, BookingRequestService bookings, BookingRequestRepository requests,
                                GenieTopupService topups, GatewayIntentRepository intents) {
        this.links = links; this.bookings = bookings; this.requests = requests; this.topups = topups; this.intents = intents;
    }

    /** 404 for a forged, edited or expired token and for another user's token: never reveals whose it is. */
    public PaymentReturn status(Long userId, String token) {
        var t = links.read(token).filter(x -> x.userId().equals(userId))
                .orElseThrow(() -> new ResourceNotFoundException("Payment return not found"));
        return switch (t.flow()) {
            case BOOKING, BOOKING_SAVED_CARD -> booking(userId, t);
            case TOPUP, TOPUP_SAVED_CARD -> topup(userId, t);
            case ADD_CARD -> addCard(userId, t);
        };
    }

    private PaymentReturn addCard(Long userId, PaymentReturnLinks.Ticket t) {
        if (t.refId() == null || cardRegistrations == null) // page started before registrations existed
            return new PaymentReturn(t.flow().name(), "UNVERIFIED", "SAVED_CARDS", null, null, null,
                    "RELOAD_SAVED_CARDS", Instant.now(), null, null);
        var r = cardRegistrations.status(userId, t.refId());
        String status = "DUPLICATE".equals(r.status()) ? "SUCCEEDED" : r.status();
        return new PaymentReturn(t.flow().name(), status, "SAVED_CARDS", null, null, null,
                "DUPLICATE".equals(r.status()) ? "CARD_ALREADY_SAVED" : null, Instant.now(), r.registrationId(), r.cardId());
    }

    private PaymentReturn booking(Long userId, PaymentReturnLinks.Ticket t) {
        if (t.refId() == null) throw new ResourceNotFoundException("Payment return not found");
        try { bookings.refreshPayment(userId, t.refId()); }
        catch (ResourceNotFoundException e) { throw e; }
        catch (RuntimeException e) { log.info("Return refresh for booking request {} not applied: {}", t.refId(), e.getMessage()); }
        var r = requests.findById(t.refId()).filter(x -> userId.equals(x.getUserId()))
                .orElseThrow(() -> new ResourceNotFoundException("Payment return not found"));
        return new PaymentReturn(t.flow().name(), bookingStatus(r.getStatus(), r.getPaymentStatus()), "BOOKING",
                r.getRequestId(), r.getJobId(), null, null, Instant.now(), null, null);
    }

    private PaymentReturn topup(Long userId, PaymentReturnLinks.Ticket t) {
        if (t.refId() == null) throw new ResourceNotFoundException("Payment return not found");
        String status;
        try { status = topups.refresh(userId, t.refId()).status(); }
        catch (ResourceNotFoundException e) { throw e; }
        catch (RuntimeException e) {
            log.info("Return refresh for top-up {} not applied: {}", t.refId(), e.getMessage());
            status = intents.findById(t.refId()).filter(i -> userId.equals(i.getUserId()))
                    .orElseThrow(() -> new ResourceNotFoundException("Payment return not found")).getStatus();
        }
        return new PaymentReturn(t.flow().name(), topupStatus(status), "WALLET", null, null, t.refId(), null, Instant.now(), null, null);
    }

    static String bookingStatus(String status, String paymentStatus) {
        if (paymentStatus != null && Set.of("PAID", "PAID_REVIEW", "RESERVED").contains(paymentStatus)) return "SUCCEEDED";
        if ("FAILED".equals(paymentStatus)) return "FAILED";
        if ("EXPIRED".equals(status)) return "EXPIRED";
        if ("CANCELLED".equals(status)) return "CANCELLED";
        return "PENDING";
    }

    static String topupStatus(String status) {
        if (status == null) return "PENDING";
        return switch (status) {
            case "SUCCEEDED", "COMPLETED", "SETTLED" -> "SUCCEEDED";
            case "FAILED" -> "FAILED";
            case "CANCELLED" -> "CANCELLED";
            case "EXPIRED" -> "EXPIRED";
            default -> "PENDING";
        };
    }

    public PaymentReturnLinks links() { return links; }
}
