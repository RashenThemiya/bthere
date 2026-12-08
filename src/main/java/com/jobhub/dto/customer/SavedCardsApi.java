package com.jobhub.dto.customer;

/** Cards saved at Genie Business. Only the brand, last four digits and expiry are ever returned. */
public final class SavedCardsApi {
    private SavedCardsApi() {}
    public record SavedCard(String cardId, String brand, String last4, String expiryMonth, String expiryYear) {}
}
