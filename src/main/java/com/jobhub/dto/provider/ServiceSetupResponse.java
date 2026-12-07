package com.jobhub.dto.provider;

import java.util.List;

public record ServiceSetupResponse(
        Long serviceTypeId,
        String name,
        String description,
        String iconUrl,
        String status,
        boolean availabilityEnabled,
        boolean serviceAreasEnabled,
        boolean optionsRequired,
        Integer minimumOptionSelections,
        Integer maximumOptionSelections,
        List<DocumentRequirement> documents,
        List<SkillRequirement> skills,
        SectionRequirement certificates,
        SectionRequirement education,
        ServiceMediaPayload icon,
        ServiceMediaPayload coverImage,
        List<ServiceMediaPayload> gallery,
        List<ServiceResponsibilityPayload> responsibilities,
        ServiceMediaPayload mapMarkerIcon
) {
    public record DocumentRequirement(
            Long documentTypeId,
            String documentTypeName,
            Long optionId,
            boolean required,
            boolean requiresApproval,
            String documentTypeCode,
            DocumentCaptureConfig captureConfig
    ) {
    }

    public record SkillRequirement(
            Long skillId,
            String name,
            boolean required,
            boolean requiresApproval
    ) {
    }

    public record SectionRequirement(String level, boolean requiresApproval) {
    }
}
