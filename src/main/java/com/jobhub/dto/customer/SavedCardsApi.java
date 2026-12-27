package com.jobhub.dto.customer;

/** Cards saved at Genie Business. Only the brand, last four digits and expiry are ever returned. */
public final class SavedCardsApi {
    private SavedCardsApi() {}
    public record SavedCard(String cardId, String brand, String last4, String expiryMonth, String expiryYear) {}
    /**
     * Response of POST saved-cards: the original Checkout fields plus the registration to poll.
     * status stays PENDING here; read the registration for the outcome.
     */
    public record AddCardCheckout(String actionUrl, java.util.Map<String, String> fields, String status, String provider,
                                  String launchMode, String returnUrl, Long registrationId, java.time.Instant expiresAt) {}
    /** status: PENDING, SUCCEEDED, DUPLICATE (card already saved; cardId is the existing card), FAILED, CANCELLED, EXPIRED. */
    public record Registration(Long registrationId, String status, String cardId, java.time.Instant expiresAt,
                               java.time.Instant completedAt) {}
}
