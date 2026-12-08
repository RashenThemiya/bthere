package com.jobhub.controller.customer;

import com.jobhub.dto.customer.SavedCardsApi.SavedCard;
import com.jobhub.dto.job.BookingRequestsApi.Checkout;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.finance.GenieCardService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.util.List;

/** Cards saved at Genie Business. Card numbers are entered only on Genie's page, never in the app. */
@RestController @RequiredArgsConstructor @org.springframework.validation.annotation.Validated
@RequestMapping("/api/v1/customers/me/saved-cards")
@PreAuthorize("hasRole('CUSTOMER')")
public class CustomerSavedCardController {
    private final GenieCardService cards;

    /** Empty while Genie is not the selected gateway. */
    @GetMapping
    public List<SavedCard> list(@AuthenticationPrincipal AuthenticatedUser user) { return cards.list(user.id()); }

    /** Returns a Genie page (launchMode REDIRECT) to enter a card; nothing is charged. Reload the list afterwards. */
    @PostMapping
    public Checkout add(@AuthenticationPrincipal AuthenticatedUser user) { return cards.startAddCard(user.id()); }

    @DeleteMapping("/{cardId}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@AuthenticationPrincipal AuthenticatedUser user,
                       @PathVariable @jakarta.validation.constraints.Pattern(regexp = "[A-Za-z0-9_-]{1,64}") String cardId) {
        cards.remove(user.id(), cardId);
    }
}
