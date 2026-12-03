package com.jobhub.service.support;

import com.jobhub.exception.InvalidInputException;

import java.util.List;
import java.util.Locale;

/** Which app (customer or provider) a signed-in user is acting as, and language-code normalisation. */
public final class SupportAudience {
    public static final String CUSTOMER = "CUSTOMER", PROVIDER = "SERVICE_PROVIDER", ALL = "ALL";

    private SupportAudience() {}

    /** The requested audience if the user holds that role; otherwise SERVICE_PROVIDER when held, else CUSTOMER. */
    public static String resolve(List<String> roles, String requested) {
        if (requested != null && !requested.isBlank()) {
            String value = requested.trim().toUpperCase(Locale.ROOT);
            if (!(CUSTOMER.equals(value) || PROVIDER.equals(value)) || !roles.contains(value)) {
                throw new InvalidInputException("audience must be one of your account types", "AUDIENCE_NOT_ALLOWED");
            }
            return value;
        }
        return roles.contains(PROVIDER) ? PROVIDER : CUSTOMER;
    }

    /** "si", "SI", "si-LK", "si_LK" → "si"; null/blank → null; anything else → 400 INVALID_LANGUAGE. */
    public static String language(String value) {
        if (value == null || value.isBlank()) return null;
        String head = value.trim().split("[-_]")[0].toLowerCase(Locale.ROOT);
        if (!head.matches("[a-z]{2,3}")) throw new InvalidInputException("lang must be a 2-3 letter language code", "INVALID_LANGUAGE");
        return head;
    }
}
