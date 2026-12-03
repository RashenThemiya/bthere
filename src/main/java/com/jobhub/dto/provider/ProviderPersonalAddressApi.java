package com.jobhub.dto.provider;

import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.Instant;

/** GET / PUT / DELETE /api/v1/providers/me/personal-address. See docs/PROVIDER_PERSONAL_INFO_API.md. */
public final class ProviderPersonalAddressApi {
    private ProviderPersonalAddressApi() {}

    /** Full replacement: an omitted optional field is saved as null. */
    public record Request(
            @NotBlank(message = "Address line 1 is required")
            @Size(max = 255, message = "Address line 1 must not exceed 255 characters")
            String addressLine1,
            @Size(max = 255, message = "Address line 2 must not exceed 255 characters")
            String addressLine2,
            @NotBlank(message = "City is required")
            @Size(max = 100, message = "City must not exceed 100 characters")
            String city,
            @Size(max = 100, message = "District must not exceed 100 characters")
            String district,
            @Size(max = 100, message = "Province must not exceed 100 characters")
            String province,
            @Pattern(regexp = "^\\s*$|^\\s*[A-Za-z0-9][A-Za-z0-9 -]{1,18}[A-Za-z0-9]\\s*$",
                    message = "Postal code must be 3-20 letters, digits, spaces or hyphens")
            String postalCode,
            @Pattern(regexp = "^\\s*$|^\\s*[A-Za-z]{2}\\s*$", message = "Country code must be a 2-letter ISO code")
            String countryCode,
            @DecimalMin(value = "-90", message = "Latitude must be between -90 and 90")
            @DecimalMax(value = "90", message = "Latitude must be between -90 and 90")
            BigDecimal latitude,
            @DecimalMin(value = "-180", message = "Longitude must be between -180 and 180")
            @DecimalMax(value = "180", message = "Longitude must be between -180 and 180")
            BigDecimal longitude
    ) {}

    public record Address(String addressLine1, String addressLine2, String city, String district, String province,
                          String postalCode, String countryCode, BigDecimal latitude, BigDecimal longitude,
                          Instant updatedAt) {}

    /** {@code address} is null when the provider has not saved one (or cleared it). */
    public record Response(Address address) {}
}
