package com.jobhub.dto.provider;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.time.Instant;

/** Versioned, local-first initial enrollment; legacy management DTOs keep their meaning. */
public final class RegistrationSubmissionApi {
    private RegistrationSubmissionApi() {}
    public record Begin(@NotNull @Positive Long serviceId,
                        @NotEmpty @Size(max=100) List<@NotNull @Positive Long> optionIds,
                        boolean resumeLegacy) {}
    public record Session(String submissionId, String state, String configurationRevision,
                          Instant expiresAt, Receipt receipt) {}
    public record Upload(String uploadId, String key, String contentType, long size, Instant expiresAt) {}
    public record Submit(@NotBlank String configurationRevision,
                         @NotNull @Valid ProviderServiceRegistrationRequest registration,
                         @Size(max=100) List<@NotNull @Valid OptionSchedule> optionSchedules) {
        public Submit(String revision,ProviderServiceRegistrationRequest registration) { this(revision,registration,null); }
    }
    public record OptionSchedule(@NotNull @Positive Long optionId,
                                 @NotNull @Valid ProviderScheduleRequest availability,
                                 @NotNull @Size(max=366) List<@NotNull @Valid ProviderUnavailableDateRequest> unavailableDates) {}
    public record Receipt(String submissionId, String submissionState, Instant submittedAt,
                          Long assignmentId, List<Long> optionIds, List<Long> providerOptionIds,
                          boolean setupComplete, String verificationStatus,
                          ProviderOnboardingResponse completion) {}
}
