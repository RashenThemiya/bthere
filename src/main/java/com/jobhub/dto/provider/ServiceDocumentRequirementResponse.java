package com.jobhub.dto.provider;

import com.jobhub.entity.provider.DocumentType;

public record ServiceDocumentRequirementResponse(
        Long documentTypeId,
        String documentTypeName,
        String description,
        boolean hasExpiry,
        Long optionId,
        boolean required,
        boolean requiresApproval,
        String issuedDateMode,
        String expiryDateMode,
        java.util.List<DocumentPartDefinition> parts,
        /* Stable identifier, the same on every server; null when not configured. */
        String documentTypeCode,
        /* Presentation-only capture guide; null means free crop. Never affects required/approval. */
        DocumentCaptureConfig captureConfig
) {
    public static ServiceDocumentRequirementResponse of(DocumentType type, Long optionId,
                                                        boolean required, boolean requiresApproval) {
        return new ServiceDocumentRequirementResponse(type.getDocumentTypeId(), type.getName(),
                type.getDescription(), type.isHasExpiry(), optionId, required, requiresApproval,
                type.effectiveIssuedDateMode(), type.effectiveExpiryDateMode(), type.effectiveParts(),
                type.getCode(), type.effectiveCaptureConfig());
    }
}
