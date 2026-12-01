package com.jobhub.dto.provider;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** PUT /api/v1/providers/me/profile/availability: change only the availability status. */
public final class ProviderAvailabilityStatusApi {
    private ProviderAvailabilityStatusApi() {}

    public record Request(
            @NotBlank(message = "Availability status is required")
            @Pattern(regexp = "^(AVAILABLE|UNAVAILABLE|OFFLINE)$",
                    message = "Availability status must be AVAILABLE, UNAVAILABLE or OFFLINE")
            String availabilityStatus) {}

    /** availabilityStatus as saved, plus the provider account status (ACTIVE or SUSPENDED). */
    public record Response(Long serviceProviderId, String availabilityStatus, String status) {}
}
