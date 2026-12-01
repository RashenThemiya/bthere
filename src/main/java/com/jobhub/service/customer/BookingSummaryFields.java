package com.jobhub.service.customer;

import com.fasterxml.jackson.databind.JsonNode;
import com.jobhub.exception.InvalidInputException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/** Small summary values shared by the provider booking list and the live offers list. */
public final class BookingSummaryFields {
    private BookingSummaryFields() {}

    /** Caregiver booking field whose answer is shown on provider request cards. */
    public static final String HOSPITAL_NAME_FIELD = "CG_HOSPITAL_NAME";
    static final String INVALID_SCHEDULED_DATE = "INVALID_SCHEDULED_DATE";

    /** Null/blank means "no filter"; anything else must be a real calendar date in YYYY-MM-DD form. */
    static LocalDate scheduledDate(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return LocalDate.parse(raw.trim(), DateTimeFormatter.ISO_LOCAL_DATE);
        } catch (DateTimeParseException e) {
            throw new InvalidInputException("scheduledDate must be a valid date in YYYY-MM-DD format",
                    INVALID_SCHEDULED_DATE);
        }
    }

    /** True when the market-local start falls on the given market-local date. */
    static boolean startsOn(LocalDateTime marketLocalStart, LocalDate date) {
        return marketLocalStart != null && marketLocalStart.toLocalDate().equals(date);
    }

    /** Only a non-blank text answer is a usable hospital name; anything else is null. */
    public static String hospitalName(JsonNode value) {
        if (value == null || !value.isTextual()) return null;
        String name = value.asText().trim();
        return name.isEmpty() ? null : name;
    }
}
