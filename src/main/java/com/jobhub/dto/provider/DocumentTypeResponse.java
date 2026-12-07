package com.jobhub.dto.provider;

public record DocumentTypeResponse(
        Long id,
        String name,
        String description,
        boolean hasExpiry,
        String status,
        String issuedDateMode,
        String expiryDateMode,
        java.util.List<DocumentPartDefinition> parts,
        /* Stable identifier, the same on every server; null when not configured. */
        String code,
        /* Presentation-only capture guide; null means free crop. */
        DocumentCaptureConfig captureConfig
) {
}
