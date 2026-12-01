package com.jobhub.dto.provider;

import java.time.LocalDateTime;

public record ProviderServiceOptionResponse(
        Long providerOptionId,
        Long optionId,
        String code,
        String name,
        String providerStatus,
        String adminStatus,
        String verificationStatus,
        Long reviewedBy,
        LocalDateTime reviewedAt,
        String reviewNote,
        // The option's own admin-configured icon (canonical for shared options); null when not set.
        // Never falls back to the parent service icon.
        ServiceMediaPayload icon
) {}
