package com.jobhub.controller.customer;

import com.jobhub.dto.customer.SavedCardsApi.SavedCard;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.finance.GenieCardService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.util.List;

/**
 * Cards saved at Genie Business, for customers (bookings, top-ups) and providers (top-ups). Card numbers are entered
 * only on Genie's page, never in the app. /api/v1/customers/me/saved-cards is the original path; both work.
 */
@RestController @RequiredArgsConstructor @org.springframework.validation.annotation.Validated
@RequestMapping({"/api/v1/me/saved-cards", "/api/v1/customers/me/saved-cards"})
@PreAuthorize("hasAnyRole('CUSTOMER','SERVICE_PROVIDER')")
public class CustomerSavedCardController {
    private final GenieCardService cards;
    private final com.jobhub.service.finance.CardRegistrationService registrations;

    /** Empty while Genie is not the selected gateway. */
    @GetMapping
    public List<SavedCard> list(@AuthenticationPrincipal AuthenticatedUser user) { return cards.list(user.id()); }

    /**
     * Returns a Genie page (launchMode REDIRECT) to enter a card, plus registrationId to poll. The same Idempotency-Key, or
     * any call while a page is still open, returns that page again instead of starting another LKR 1.00 verification.
     */
    @PostMapping
    public com.jobhub.dto.customer.SavedCardsApi.AddCardCheckout add(@AuthenticationPrincipal AuthenticatedUser user,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return registrations.start(user.id(), idempotencyKey);
    }

    /** Outcome of one add-card page; 404 unless it is the caller's. */
    @GetMapping("/registrations/{registrationId}")
    public com.jobhub.dto.customer.SavedCardsApi.Registration registration(@AuthenticationPrincipal AuthenticatedUser user,
                                                                           @PathVariable Long registrationId) {
        return registrations.status(user.id(), registrationId);
    }

    @DeleteMapping("/{cardId}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@AuthenticationPrincipal AuthenticatedUser user,
                       @PathVariable @jakarta.validation.constraints.Pattern(regexp = "[A-Za-z0-9_-]{1,64}") String cardId) {
        cards.remove(user.id(), cardId);
    }
}
