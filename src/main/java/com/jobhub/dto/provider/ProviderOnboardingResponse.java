package com.jobhub.dto.provider;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

public record ProviderOnboardingResponse(
        boolean profileCompleted,
        boolean marketSelected,
        boolean serviceSelected,
        boolean allActiveServicesApproved,
        int completionPercentage,
        String nextStep,
        List<ServiceProgress> services
) {
    /** Setup states, worst first. */
    public static final String INCOMPLETE = "INCOMPLETE", NEEDS_CORRECTION = "NEEDS_CORRECTION",
            IN_REVIEW = "IN_REVIEW", COMPLETE = "COMPLETE";

    /**
     * One service registration (assignment). The first thirteen components are the original contract and keep their
     * meaning: each *Completed flag is true only once the item is approved where approval is required.
     * setupState, commonOutstanding, options and editPolicy were added for the option-level completion summary.
     */
    public record ServiceProgress(
            Long assignmentId,
            Long serviceTypeId,
            String serviceName,
            boolean documentsCompleted,
            boolean skillsCompleted,
            boolean certificatesCompleted,
            boolean educationCompleted,
            boolean availabilityCompleted,
            boolean serviceAreasCompleted,
            boolean optionsCompleted,
            boolean customRequirementsCompleted,
            String verificationStatus,
            String effectiveStatus,
            String setupState,
            List<Outstanding> commonOutstanding,
            List<OptionProgress> options,
            com.jobhub.service.provider.RegistrationEditGuard.EditPolicy editPolicy
    ) {
        public ServiceProgress(Long assignmentId, Long serviceTypeId, String serviceName, boolean documentsCompleted,
                               boolean skillsCompleted, boolean certificatesCompleted, boolean educationCompleted,
                               boolean availabilityCompleted, boolean serviceAreasCompleted, boolean optionsCompleted,
                               boolean customRequirementsCompleted, String verificationStatus, String effectiveStatus) {
            this(assignmentId, serviceTypeId, serviceName, documentsCompleted, skillsCompleted, certificatesCompleted,
                    educationCompleted, availabilityCompleted, serviceAreasCompleted, optionsCompleted,
                    customRequirementsCompleted, verificationStatus, effectiveStatus, null, List.of(), List.of(), null);
        }
    }

    /** One registered option, listed once under the assignment that holds it. */
    public record OptionProgress(
            Long providerOptionId,
            Long optionId,
            Long assignmentId,
            Long registeredUnderAssignmentId,
            Long configurationServiceTypeId,
            List<Long> linkedServiceTypeIds,
            String setupState,
            String verificationStatus,
            String adminStatus,
            String providerStatus,
            List<Outstanding> outstanding,
            List<String> actions,
            /** Authoritative: computed by the same guard that every provider mutation enforces. */
            com.jobhub.service.provider.RegistrationEditGuard.EditPolicy editPolicy
    ) {}

    /**
     * Requirements of one category in one state. Lists are present only when they apply to the category.
     * category: FIELDS, DOCUMENTS, SKILLS, CERTIFICATES, EDUCATION, AVAILABILITY, SERVICE_AREAS, OPTION_SELECTION.
     * scope: COMMON (whole assignment) or OPTION. state: MISSING, EXPIRED, REJECTED, SUBMITTED.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Outstanding(
            String category,
            String scope,
            String state,
            List<Long> fieldIds,
            List<Long> submissionIds,
            List<Long> documentTypeIds,
            List<Long> documentIds,
            List<Long> skillIds,
            List<Long> recordIds,
            List<String> deliveryModes,
            Integer minimumSelections,
            Integer selectedCount
    ) {}
}
