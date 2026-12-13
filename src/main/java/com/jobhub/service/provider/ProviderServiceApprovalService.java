package com.jobhub.service.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobhub.entity.provider.*;
import com.jobhub.repository.provider.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class ProviderServiceApprovalService {

    private final ServiceProviderTypeAssignmentRepository assignmentRepository;
    private final ServiceTypeDocumentRequirementRepository requirementRepository;
    private final ServiceProviderDocumentRepository documentRepository;
    private final ServiceProviderTypeRepository typeRepository;
    private final ServiceTypeSkillRepository skillRepository;
    private final ProviderServiceSkillRepository providerSkillRepository;
    private final ProviderProfessionalCertificateRepository certificateRepository;
    private final ProviderEducationQualificationRepository educationRepository;
    private final ServiceProviderAvailabilityRepository availabilityRepository;
    private final ServiceProviderServiceAreaRepository serviceAreaRepository;
    private final ProviderServiceOptionRepository providerOptionRepository;
    private final ServiceOptionRepository optionRepository;
    private final ServiceCustomFieldRepository customFieldRepository;
    private final ProviderCustomFieldSubmissionRepository customSubmissionRepository;
    private final ObjectMapper objectMapper;
    private final ProviderProfileFields profileFields;

    public void refreshProviderApprovals(Long providerId) {
        List<ServiceProviderTypeAssignment> assignments =
                assignmentRepository.findAllByServiceProviderId(providerId);

        for (ServiceProviderTypeAssignment assignment : assignments) {
            if (assignment.isEmergencyOverride()
                    && (assignment.getEmergencyOverrideExpiresAt() == null
                    || assignment.getEmergencyOverrideExpiresAt().isAfter(java.time.LocalDateTime.now()))) {
                assignment.setVerificationStatus("APPROVED");
                continue;
            }
            if (assignment.isEmergencyOverride()) {
                assignment.setEmergencyOverride(false);
            }
            Set<Long> required = requiredDocumentTypeIds(assignment);
            Set<Long> satisfied = satisfiedDocumentTypeIds(providerId, assignment);
            boolean complete = satisfied.containsAll(required)
                    && skillsComplete(assignment)
                    && certificatesComplete(assignment)
                    && educationComplete(assignment)
                    && availabilityComplete(assignment)
                    && serviceAreasComplete(assignment)
                    && optionsComplete(assignment)
                    && customRequirementsComplete(assignment);
            assignment.setVerificationStatus(complete ? "APPROVED" : "PENDING");
        }
        assignmentRepository.saveAll(assignments);
    }

    public Set<Long> requiredDocumentTypeIds(Long providerTypeId) {
        return requirementRepository.findAllByServiceProviderTypeId(providerTypeId)
                .stream()
                .filter(ServiceTypeDocumentRequirement::isMandatory)
                .filter(item -> item.getOptionId() == null)
                .map(ServiceTypeDocumentRequirement::getDocumentTypeId)
                .collect(java.util.stream.Collectors.toSet());
    }

    public Set<Long> requiredDocumentTypeIds(ServiceProviderTypeAssignment assignment) {
        Set<Long> selectedOptions = selectedOptionIds(assignment.getAssignmentId());
        return sharedDocumentRequirements(assignment, selectedOptions).stream()
                .filter(ServiceTypeDocumentRequirement::isMandatory)
                .filter(item -> item.getOptionId() == null
                        || selectedOptions.contains(item.getOptionId()))
                .map(ServiceTypeDocumentRequirement::getDocumentTypeId)
                .collect(java.util.stream.Collectors.toSet());
    }

    public Set<Long> approvedDocumentTypeIds(Long providerId) {
        Set<Long> result = new HashSet<>();
        documentRepository.findAllByServiceProviderIdAndVerificationStatus(
                        providerId,
                        "APPROVED"
                )
                .stream()
                .filter(document -> document.getExpiryDate() == null
                        || !document.getExpiryDate().isBefore(LocalDate.now()))
                .map(ServiceProviderDocument::getDocumentTypeId)
                .forEach(result::add);
        return result;
    }

    public Set<Long> satisfiedDocumentTypeIds(Long providerId, Long providerTypeId) {
        List<ServiceProviderDocument> documents = documentRepository
                .findAllByServiceProviderIdOrderByCreatedAtDesc(providerId);
        Set<Long> result = new HashSet<>();
        for (ServiceTypeDocumentRequirement requirement : requirementRepository
                .findAllByServiceProviderTypeId(providerTypeId)) {
            if (!requirement.isMandatory() || requirement.getOptionId() != null) {
                continue;
            }
            documents.stream()
                    .filter(document -> document.getDocumentTypeId()
                            .equals(requirement.getDocumentTypeId()))
                    .filter(document -> document.getExpiryDate() == null
                            || !document.getExpiryDate().isBefore(LocalDate.now()))
                    .filter(document -> !requirement.isRequiresApproval()
                            || "APPROVED".equals(document.getVerificationStatus()))
                    .findFirst()
                    .ifPresent(document -> result.add(document.getDocumentTypeId()));
        }
        return result;
    }

    public Set<Long> satisfiedDocumentTypeIds(
            Long providerId, ServiceProviderTypeAssignment assignment) {
        Set<Long> required = requiredDocumentTypeIds(assignment);
        return approvedOrAcceptedDocumentTypeIds(providerId, assignment, required);
    }

    private Set<Long> approvedOrAcceptedDocumentTypeIds(
            Long providerId, ServiceProviderTypeAssignment assignment, Set<Long> requiredIds) {
        Set<Long> selectedOptions = selectedOptionIds(assignment.getAssignmentId());
        List<ServiceTypeDocumentRequirement> requirements = sharedDocumentRequirements(assignment, selectedOptions);
        List<ServiceProviderDocument> documents = documentRepository
                .findAllByServiceProviderIdOrderByCreatedAtDesc(providerId);
        Set<Long> result = new HashSet<>();
        List<ServiceTypeDocumentRequirement> applicable = requirements.stream()
                .filter(ServiceTypeDocumentRequirement::isMandatory)
                .filter(item -> item.getOptionId() == null
                        || selectedOptions.contains(item.getOptionId()))
                .toList();
        requiredIds.forEach(documentTypeId -> {
            boolean requiresApproval = applicable.stream()
                    .filter(item -> item.getDocumentTypeId().equals(documentTypeId))
                    .anyMatch(ServiceTypeDocumentRequirement::isRequiresApproval);
            documents.stream()
                        .filter(document -> document.getDocumentTypeId().equals(documentTypeId))
                        .filter(document -> document.getExpiryDate() == null
                                || !document.getExpiryDate().isBefore(LocalDate.now()))
                        .filter(document -> !requiresApproval
                                || "APPROVED".equals(document.getVerificationStatus()))
                        .findFirst()
                        .ifPresent(document -> result.add(document.getDocumentTypeId()));
        });
        return result;
    }

    public boolean documentsComplete(ServiceProviderTypeAssignment assignment) {
        return satisfiedDocumentTypeIds(assignment.getServiceProviderId(), assignment)
                .containsAll(requiredDocumentTypeIds(assignment));
    }

    /** Review gate for v2 options; accepting an option cannot expose unapproved evidence. */
    public boolean enrollmentEvidenceApproved(ServiceProviderTypeAssignment assignment) {
        return documentsComplete(assignment) && skillsComplete(assignment) && certificatesComplete(assignment)
                && educationComplete(assignment) && availabilityComplete(assignment)
                && serviceAreasComplete(assignment) && customRequirementsComplete(assignment);
    }

    private Set<Long> selectedOptionIds(Long assignmentId) {
        return effectiveApprovalOptions(assignmentId).stream()
                .map(ProviderServiceOption::getOptionId)
                .collect(java.util.stream.Collectors.toSet());
    }

    /** V2 additions are reviewed independently of an already approved sibling. Legacy rows are unchanged. */
    private List<ProviderServiceOption> effectiveApprovalOptions(Long assignmentId) {
        var selected = providerOptionRepository.findAllByAssignmentId(assignmentId);
        boolean hasApproved = selected.stream().anyMatch(o -> "APPROVED".equals(o.getVerificationStatus()));
        return !hasApproved ? selected : selected.stream().filter(o -> o.getInitialSubmissionId() == null
                || "APPROVED".equals(o.getVerificationStatus())).toList();
    }

    public boolean skillsComplete(ServiceProviderTypeAssignment assignment) {
        List<ServiceTypeSkill> required = skillRepository
                .findAllByServiceProviderTypeIdOrderByNameAsc(assignment.getServiceProviderTypeId())
                .stream().filter(ServiceTypeSkill::isMandatory).toList();
        List<ProviderServiceSkill> selected = providerSkillRepository
                .findAllByAssignmentId(assignment.getAssignmentId());
        return required.stream().allMatch(skill -> selected.stream().anyMatch(item ->
                item.getSkillId().equals(skill.getSkillId())
                        && (!skill.isRequiresApproval()
                        || "APPROVED".equals(item.getVerificationStatus()))));
    }

    public boolean certificatesComplete(ServiceProviderTypeAssignment assignment) {
        ServiceProviderType type = typeRepository.findById(assignment.getServiceProviderTypeId())
                .orElse(null);
        if (type == null || !"REQUIRED".equals(type.getCertificateRequirement())) {
            return true;
        }
        return certificateRepository.findAllByAssignmentIdOrderByCreatedAtDesc(
                        assignment.getAssignmentId()).stream()
                .filter(item -> item.getExpiryDate() == null
                        || !item.getExpiryDate().isBefore(LocalDate.now()))
                .anyMatch(item -> !type.isCertificateRequiresApproval()
                        || "APPROVED".equals(item.getVerificationStatus()));
    }

    public boolean educationComplete(ServiceProviderTypeAssignment assignment) {
        ServiceProviderType type = typeRepository.findById(assignment.getServiceProviderTypeId())
                .orElse(null);
        if (type == null || !"REQUIRED".equals(type.getEducationRequirement())) {
            return true;
        }
        return educationRepository.findAllByAssignmentIdOrderByCreatedAtDesc(
                        assignment.getAssignmentId()).stream()
                .anyMatch(item -> !type.isEducationRequiresApproval()
                        || "APPROVED".equals(item.getVerificationStatus()));
    }

    public boolean availabilityComplete(ServiceProviderTypeAssignment assignment) {
        ServiceProviderType type = typeRepository.findById(assignment.getServiceProviderTypeId())
                .orElse(null);
        if (type == null || !type.isAvailabilityEnabled()) {
            return true;
        }
        boolean parentComplete = assignment.isAvailableAnyDay()
                || !availabilityRepository
                .findAllByAssignmentIdAndScheduleTypeOrderByDayOfWeekAscStartTimeAsc(
                        assignment.getAssignmentId(), "WEEKLY").isEmpty();
        if (parentComplete) return true;
        var selected = effectiveApprovalOptions(assignment.getAssignmentId());
        return !selected.isEmpty() && selected.stream().allMatch(option -> option.getScheduleAnyDay() != null);
    }

    public boolean serviceAreasComplete(ServiceProviderTypeAssignment assignment) {
        Set<Long> selectedOptionIds = selectedOptionIds(assignment.getAssignmentId());
        if (selectedOptionIds.isEmpty()) return true;

        return optionRepository.findAllByOptionIdInAndServiceProviderTypeIdAndStatus(
                        selectedOptionIds, assignment.getServiceProviderTypeId(), "ACTIVE")
                .stream()
                .filter(ServiceOption::isLocationEnabled)
                .allMatch(option -> option.getDeliveryModes().stream()
                        .filter(mode -> !"ONLINE".equals(mode))
                        .allMatch(mode -> serviceAreaRepository
                                .existsByAssignmentIdAndOptionIdAndDeliveryMode(
                                        assignment.getAssignmentId(), option.getOptionId(), mode)));
    }

    public boolean optionsComplete(ServiceProviderTypeAssignment assignment) {
        ServiceProviderType type = typeRepository.findById(assignment.getServiceProviderTypeId())
                .orElse(null);
        if (type == null || !type.isOptionsRequired()) {
            return true;
        }
        int minimum = type.getMinimumOptionSelections() == null
                ? 1 : type.getMinimumOptionSelections();
        long approved = providerOptionRepository.findAllByAssignmentId(assignment.getAssignmentId())
                .stream().filter(item -> "APPROVED".equals(item.getVerificationStatus())).count();
        return approved >= minimum;
    }

    public boolean customRequirementsComplete(ServiceProviderTypeAssignment assignment) {
        Set<Long> selectedOptions = selectedOptionIds(assignment.getAssignmentId());
        Map<Long, ServiceCustomField> definitions = new java.util.LinkedHashMap<>();
        customFieldRepository.findAllByServiceProviderTypeIdAndScopeAndStatusOrderByDisplayOrderAscLabelAsc(
                        assignment.getServiceProviderTypeId(), "PROVIDER_REQUIREMENT", "ACTIVE")
                .stream().filter(f -> f.effectiveOptionIds().isEmpty())
                .forEach(f -> definitions.put(f.getFieldId(), f));
        for (Long optionId : selectedOptions) {
            var option = optionRepository.findById(optionId).orElseThrow(() ->
                    new IllegalArgumentException("Selected service option no longer exists"));
            customFieldRepository.findAllByServiceProviderTypeIdAndScopeAndStatusOrderByDisplayOrderAscLabelAsc(
                            option.getServiceProviderTypeId(), "PROVIDER_REQUIREMENT", "ACTIVE").stream()
                    .filter(f -> f.appliesToOptions(Set.of(optionId)))
                    .forEach(f -> definitions.put(f.getFieldId(), f));
            customFieldRepository.findSharedForOption(optionId).stream()
                    .filter(f -> "PROVIDER_REQUIREMENT".equals(f.getScope()) && "ACTIVE".equals(f.getStatus())
                            && f.appliesToOptions(Set.of(optionId)))
                    .forEach(f -> definitions.put(f.getFieldId(), f));
        }
        List<ServiceCustomField> fields = List.copyOf(definitions.values());
        Map<Long, ProviderCustomFieldSubmission> submissions = new java.util.HashMap<>();
        customSubmissionRepository.findAllByAssignmentId(assignment.getAssignmentId())
                .forEach(item -> submissions.put(item.getFieldId(), item));
        Map<String, ServiceCustomField> byCode = new java.util.HashMap<>();
        fields.forEach(item -> byCode.put(item.getCode(), item));

        return fields.stream()
                .filter(ServiceCustomField::isRequired)
                .filter(field -> field.appliesToOptions(selectedOptions))
                .filter(field -> conditionApplies(
                        assignment, field, byCode, submissions))
                .allMatch(field -> {
                    if (field.isProfileBacked()) {
                        return profileValue(assignment, field).provided();
                    }
                    ProviderCustomFieldSubmission submission = submissions.get(field.getFieldId());
                    if (submission == null) {
                        submission = reusableSubmission(assignment, field).orElse(null);
                    }
                    return submission != null && (!field.isRequiresApproval()
                            || "APPROVED".equals(submission.getVerificationStatus()));
                });
    }

    public java.util.Optional<ProviderCustomFieldSubmission> reusableSubmission(
            ServiceProviderTypeAssignment assignment, ServiceCustomField field) {
        if (field.isProfileBacked()) return java.util.Optional.empty();
        String reuseScope = field.getReuseScope() == null
                ? "ASSIGNMENT" : field.getReuseScope();
        return customSubmissionRepository
                .findAllByProviderIdAndReusableCodeAndVerificationStatusOrderByUpdatedAtDesc(
                        assignment.getServiceProviderId(), field.getCode(), "APPROVED")
                .stream()
                .filter(item -> field.getFieldType().equals(item.getReusableFieldType()))
                .filter(item -> field.getFieldId().equals(item.getFieldId())
                        || !"ASSIGNMENT".equals(reuseScope) && ("PROVIDER".equals(reuseScope)
                        || assignment.getServiceProviderTypeId()
                        .equals(item.getServiceProviderTypeId())))
                .findFirst();
    }

    private List<ServiceTypeDocumentRequirement> sharedDocumentRequirements(
            ServiceProviderTypeAssignment assignment, Set<Long> selectedOptions) {
        Map<String, ServiceTypeDocumentRequirement> result = new java.util.LinkedHashMap<>();
        requirementRepository.findAllByServiceProviderTypeId(assignment.getServiceProviderTypeId()).stream()
                .filter(r -> r.getOptionId() == null)
                .forEach(r -> result.put("common:" + r.getDocumentTypeId(), r));
        for (Long optionId : selectedOptions) {
            var option = optionRepository.findById(optionId).orElseThrow(() ->
                    new IllegalArgumentException("Selected service option no longer exists"));
            requirementRepository.findAllByServiceProviderTypeId(option.getServiceProviderTypeId()).stream()
                    .filter(r -> optionId.equals(r.getOptionId()))
                    .forEach(r -> result.put(optionId + ":" + r.getDocumentTypeId(), r));
        }
        return List.copyOf(result.values());
    }

    public boolean conditionApplies(
            ServiceProviderTypeAssignment assignment, ServiceCustomField field,
            Map<String, ServiceCustomField> byCode,
            Map<Long, ProviderCustomFieldSubmission> submissions) {
        if (field.getConditionJson() == null || field.getConditionJson().isBlank()) return true;
        try {
            JsonNode condition = objectMapper.readTree(field.getConditionJson());
            String code = condition.path("fieldCode").asText();
            if (code.isBlank()) return true;
            ServiceCustomField parent = byCode.get(code);
            ProviderCustomFieldSubmission submission = parent == null
                    ? null : submissions.get(parent.getFieldId());
            JsonNode actual;
            if (parent != null && parent.isProfileBacked()) {
                var resolved = profileValue(assignment, parent);
                if (!resolved.provided()) return false;
                actual = resolved.value();
            } else {
                if (submission == null && parent != null) {
                    submission = reusableSubmission(assignment, parent).orElse(null);
                }
                if (submission == null) return false;
                actual = objectMapper.readTree(submission.getValueJson());
            }
            if (actual.has("value")) actual = actual.get("value");
            JsonNode expected = condition.get("value");
            String operator = condition.path("operator").asText("EQUALS");
            return "NOT_EQUALS".equals(operator) ? !actual.equals(expected) : actual.equals(expected);
        } catch (Exception ignored) {
            return false;
        }
    }

    public ProviderProfileFields.Resolved profileValue(ServiceProviderTypeAssignment assignment, ServiceCustomField field) {
        return profileFields.resolve(assignment.getServiceProviderId(), field);
    }
}
