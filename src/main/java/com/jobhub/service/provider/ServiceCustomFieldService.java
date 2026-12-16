package com.jobhub.service.provider;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobhub.dto.provider.*;
import com.jobhub.entity.provider.*;
import com.jobhub.exception.ConflictException;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.repository.provider.*;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
public class ServiceCustomFieldService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.jobhub.service.engagement.BusinessNotices notices;

    public static final String PROVIDER_REQUIREMENT = "PROVIDER_REQUIREMENT";
    public static final String BOOKING_FIELD = "BOOKING_FIELD";
    /** Read-only validation for a staged revision; never writes the effective answer. */
    @Transactional(readOnly=true)
    public void validateEvidenceReplacement(Long userId,Long submissionId,JsonNode value) {
        var answer=submissionRepository.findById(submissionId).orElseThrow(() -> new ResourceNotFoundException("Provider submission not found"));
        var assignment=ownedAssignment(userId,answer.getAssignmentId());
        var field=fieldRepository.findById(answer.getFieldId()).orElseThrow(() -> new ResourceNotFoundException("Custom field not found"));
        var chosen=providerOptionRepository.findAllByAssignmentId(assignment.getAssignmentId());
        RegistrationEditGuard.requireOptionsEditable(assignment,affectedOptions(assignment,chosen,field));
        validateProviderField(userId,assignment,chosen.stream().map(ProviderServiceOption::getOptionId).collect(java.util.stream.Collectors.toSet()),field,value);
    }
    private static final Set<String> SCOPES = Set.of(PROVIDER_REQUIREMENT, BOOKING_FIELD);
    private static final Set<String> REUSE_SCOPES = Set.of("ASSIGNMENT", "SERVICE", "PROVIDER");
    private static final Set<String> FIELD_TYPES = Set.of(
            "TEXT", "TEXTAREA", "NUMBER", "BOOLEAN", "DATE", "TIME", "PHONE", "EMAIL",
            "SELECT", "MULTI_SELECT", "IMAGE_UPLOAD", "DOCUMENT_UPLOAD", "FILE_UPLOAD");

    private final ObjectMapper objectMapper;
    private final ServiceProviderTypeRepository typeRepository;
    private final ServiceOptionRepository optionRepository;
    private final ServiceCustomFieldRepository fieldRepository;
    private final ProviderCustomFieldSubmissionRepository submissionRepository;
    private final ProviderServiceOptionRepository providerOptionRepository;
    private final ServiceProviderTypeAssignmentRepository assignmentRepository;
    private final ProviderProfileService profileService;
    private final ProviderServiceApprovalService approvalService;
    private final ServiceSetupService serviceSetupService;
    private final ProviderProfileFields profileFields;
    private final ProviderEvidenceLegacyGuard evidenceGuard;

    @Transactional
    public ServiceCustomFieldResponse create(Long serviceTypeId, ServiceCustomFieldRequest request) {
        requireType(serviceTypeId);
        serviceTypeId = definitionServiceTypeId(serviceTypeId, request);
        ValidatedDefinition definition = validateDefinition(serviceTypeId, null, request);
        validateUniqueCode(serviceTypeId, null, definition);
        validateSharedCode(null, definition);
        validateCondition(serviceTypeId, null, request, definition);
        ServiceCustomField item = new ServiceCustomField();
        item.setServiceProviderTypeId(serviceTypeId);
        item.setVersion(1);
        item.setStatus("ACTIVE");
        apply(item, request, definition);
        item = fieldRepository.save(item);
        refreshSharedOptionProviders(item);
        if (item.isProfileBacked()) refreshProfileAssignments(serviceTypeId);
        return response(item);
    }

    @Transactional
    public ServiceCustomFieldResponse update(
            Long serviceTypeId, Long fieldId, ServiceCustomFieldRequest request) {
        ServiceCustomField item = requireField(serviceTypeId, fieldId);
        boolean wasProfileBacked = item.isProfileBacked();
        ValidatedDefinition definition = validateDefinition(serviceTypeId, item, request);
        serviceTypeId = item.getServiceProviderTypeId();
        validateUniqueCode(serviceTypeId, fieldId, definition);
        validateSharedCode(item, definition);
        validateCondition(serviceTypeId, item, request, definition);
        apply(item, request, definition);
        item = fieldRepository.save(item);
        synchronizeExistingSubmissionIdentity(item);
        refreshSharedOptionProviders(item);
        if (wasProfileBacked || item.isProfileBacked()) refreshProfileAssignments(serviceTypeId);
        return response(item);
    }

    @Transactional
    public ServiceCustomFieldResponse updateStatus(
            Long serviceTypeId, Long fieldId, String requestedStatus) {
        String status = requestedStatus.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("ACTIVE", "INACTIVE").contains(status)) {
            throw new IllegalArgumentException("Status must be ACTIVE or INACTIVE");
        }
        ServiceCustomField item = requireField(serviceTypeId, fieldId);
        item.setStatus(status);
        item.setVersion((item.getVersion() == null ? 1 : item.getVersion()) + 1);
        item = fieldRepository.save(item);
        refreshSharedOptionProviders(item);
        if (item.isProfileBacked()) refreshProfileAssignments(serviceTypeId);
        return response(item);
    }

    @Transactional(readOnly = true)
    public List<ServiceCustomFieldResponse> listAdmin(Long serviceTypeId) {
        requireType(serviceTypeId);
        Map<Long, ServiceCustomFieldResponse> result = new LinkedHashMap<>();
        fieldRepository.findAllByServiceProviderTypeIdOrderByDisplayOrderAscLabelAsc(serviceTypeId)
                .stream().filter(f -> f.effectiveOptionIds().isEmpty()).map(this::response)
                .forEach(f -> result.put(f.fieldId(), f));
        for (var option : optionRepository.findAllByServiceProviderTypeIdOrderByDisplayOrderAscNameAsc(serviceTypeId)) {
            listForOption(serviceTypeId, option.getOptionId(), true).forEach(f -> result.put(f.fieldId(), f));
        }
        return List.copyOf(result.values());
    }

    @Transactional(readOnly = true)
    public List<ServiceCustomFieldResponse> listForOption(
            Long serviceTypeId, Long optionId, boolean includeInactive) {
        Long configurationId = configurationServiceTypeId(serviceTypeId, optionId);
        Map<Long, ServiceCustomField> definitions = new LinkedHashMap<>();
        fieldRepository.findAllByServiceProviderTypeIdOrderByDisplayOrderAscLabelAsc(configurationId)
                .forEach(f -> definitions.put(f.getFieldId(), f));
        fieldRepository.findSharedForOption(optionId).stream().filter(f -> f.appliesToOptions(Set.of(optionId)))
                .forEach(f -> definitions.put(f.getFieldId(), f));
        return definitions.values()
                .stream().filter(field -> includeInactive || "ACTIVE".equals(field.getStatus()))
                .filter(field -> field.appliesToOptions(Set.of(optionId)))
                .map(this::response).toList();
    }

    @Transactional
    public void saveForOption(Long serviceTypeId, Long optionId,
                              List<OptionDynamicFieldRequest> requests) {
        if (requests == null) return;
        Set<Long> updatedIds = new HashSet<>();
        for (OptionDynamicFieldRequest entry : requests) {
            ServiceCustomFieldRequest definition = entry.definition();
            ServiceCustomField existing = null;
            if (entry.fieldId() != null) {
                if (!updatedIds.add(entry.fieldId())) {
                    throw new IllegalArgumentException("Dynamic fields cannot contain duplicate field IDs");
                }
                existing = requireField(serviceTypeId, entry.fieldId());
                if (!existing.appliesToOptions(Set.of(optionId))) {
                    throw new IllegalArgumentException("Dynamic field does not belong to this option");
                }
            }
            if (definition.optionId() == null && definition.optionIds() == null) {
                definition = definition.withOptionIds(existing == null
                        ? List.of(optionId) : List.copyOf(existing.effectiveOptionIds()));
            }
            Set<Long> targetOptions = requestedOptionIds(definition);
            if (!targetOptions.isEmpty() && !targetOptions.contains(optionId)) {
                throw new IllegalArgumentException("Dynamic field must apply to the edited option");
            }
            if (existing == null) create(serviceTypeId, definition);
            else update(serviceTypeId, entry.fieldId(), definition);
        }
    }

    @Transactional(readOnly = true)
    public ServiceDynamicSchemaResponse schema(Long serviceTypeId, String scope) {
        return schema(serviceTypeId, scope, null);
    }

    @Transactional(readOnly = true)
    public ServiceDynamicSchemaResponse schema(
            Long serviceTypeId, String scope, Long selectedOptionId) {
        ServiceProviderType type = requireType(serviceTypeId);
        String normalizedScope = normalizeScope(scope);
        Long configurationId = selectedOptionId == null ? serviceTypeId
                : configurationServiceTypeId(serviceTypeId, selectedOptionId);
        List<ServiceCustomField> fields = fieldRepository
                .findAllByServiceProviderTypeIdAndScopeAndStatusOrderByDisplayOrderAscLabelAsc(
                        configurationId, normalizedScope, "ACTIVE");
        List<ServiceCustomFieldResponse> common = fields.stream()
                .filter(item -> item.effectiveOptionIds().isEmpty()).map(this::response).toList();
        List<ServiceDynamicSchemaResponse.OptionSchema> optionSchemas = optionRepository
                .findAllByServiceProviderTypeIdAndStatusOrderByDisplayOrderAscNameAsc(
                        serviceTypeId, "ACTIVE").stream()
                .filter(option -> selectedOptionId == null
                        || selectedOptionId.equals(option.getOptionId()))
                .map(option -> new ServiceDynamicSchemaResponse.OptionSchema(
                        option.getOptionId(), option.getCode(), option.getName(),
                        listForOption(serviceTypeId, option.getOptionId(), false).stream()
                                .filter(field -> normalizedScope.equals(field.scope()))
                                .filter(field -> !field.optionIds().isEmpty()
                                        || !configurationId.equals(option.getServiceProviderTypeId()))
                                .toList()))
                .toList();
        if (selectedOptionId != null && optionSchemas.isEmpty()) {
            throw new ResourceNotFoundException("Active service option not found");
        }
        return new ServiceDynamicSchemaResponse(
                serviceTypeId, type.getName(), serviceSetupService.get(configurationId),
                common, optionSchemas);
    }

    /** Answers plus the assignment's submission revision, sent as the ETag. */
    public record SubmissionState(List<ProviderCustomSubmissionResponse> submissions, long revision) {}

    private static final Set<String> SUBMISSION_ACTIONS = Set.of("SET", "RESUBMIT", "OVERRIDE", "CLEAR");

    @Transactional
    public List<ProviderCustomSubmissionResponse> saveSubmissions(
            Long userId, Long assignmentId, ProviderCustomSubmissionRequest request) {
        return saveSubmissions(userId, assignmentId, request, null).submissions();
    }

    /** Strict validation for explicit enrollment, including unreviewed historical answers reused by a legacy resume. */
    @Transactional(readOnly = true)
    public void validateEnrollmentAnswers(Long userId,Long assignmentId,ProviderCustomSubmissionRequest request,
                                          Set<Long> enrolledOptions) {
        var assignment=ownedAssignment(userId,assignmentId);
        var selected=providerOptionRepository.findAllByAssignmentId(assignmentId).stream()
                .map(ProviderServiceOption::getOptionId).collect(java.util.stream.Collectors.toSet());
        for(var entry:request.submissions()) {
            var field=fieldRepository.findById(entry.fieldId()).orElseThrow(() -> new IllegalArgumentException("Custom field does not exist"));
            validateProviderField(userId,assignment,selected,field,entry.value());
        }
        // Legacy save permits identical historical values as no-ops. Explicit enrollment must not treat an invalid
        // unreviewed historical answer as a newly complete application. Reviewed shared evidence remains reusable.
        for(var answer:submissionRepository.findAllByAssignmentId(assignmentId)) {
            if("APPROVED".equals(answer.getVerificationStatus())) continue;
            var field=fieldRepository.findById(answer.getFieldId()).orElse(null);
            if(field!=null && "ACTIVE".equals(field.getStatus()) && PROVIDER_REQUIREMENT.equals(field.getScope())
                    && field.appliesToOptions(enrolledOptions) && !field.isProfileBacked())
                validateValue(userId,field,read(answer.getValueJson()));
        }
    }

    /**
     * Applies only real changes. An identical answer keeps its status and review metadata and triggers no approval
     * refresh. When anything is written, expectedRevision (from If-Match) must still be current, else 412.
     */
    @Transactional
    public SubmissionState saveSubmissions(Long userId, Long assignmentId,
                                           ProviderCustomSubmissionRequest request, Long expectedRevision) {
        ServiceProviderTypeAssignment assignment = ownedAssignment(userId, assignmentId);
        Set<Long> ids = new HashSet<>();
        request.submissions().forEach(entry -> {
            if (!ids.add(entry.fieldId())) {
                throw new IllegalArgumentException("Custom field submissions cannot contain duplicates");
            }
        });
        Map<Long, ServiceCustomField> fields = new HashMap<>();
        fieldRepository.findAllByFieldIdIn(ids).forEach(item -> fields.put(item.getFieldId(), item));
        if (fields.size() != ids.size()) {
            throw new IllegalArgumentException("One or more custom fields do not exist");
        }
        List<ProviderServiceOption> chosen = providerOptionRepository.findAllByAssignmentId(assignmentId);
        Set<Long> selectedOptionIds = chosen.stream().map(ProviderServiceOption::getOptionId)
                .collect(java.util.stream.Collectors.toSet());

        List<ProviderCustomFieldSubmission> writes = new ArrayList<>();
        List<ProviderCustomFieldSubmission> deletes = new ArrayList<>();
        for (ProviderCustomSubmissionRequest.Entry entry : request.submissions()) {
            ServiceCustomField field = fields.get(entry.fieldId());
            String action = entry.action() == null ? "SET" : entry.action().trim().toUpperCase(Locale.ROOT);
            if (!SUBMISSION_ACTIONS.contains(action)) {
                throw new IllegalArgumentException("Action must be SET, RESUBMIT, OVERRIDE or CLEAR");
            }
            RegistrationEditGuard.requireOptionsEditable(assignment, affectedOptions(assignment, chosen, field));
            Optional<ProviderCustomFieldSubmission> own = submissionRepository
                    .findByAssignmentIdAndFieldId(assignmentId, field.getFieldId());
            if ("CLEAR".equals(action)) {
                if (entry.value() != null && !entry.value().isNull()) {
                    throw new IllegalArgumentException("CLEAR must not include a value");
                }
                if (field.isProfileBacked()) {
                    throw new IllegalArgumentException("This field uses your provider profile; update the profile instead");
                }
                own.ifPresent(item -> { evidenceGuard.requireEditable("ANSWER",item.getSubmissionId(),assignment.getServiceProviderId()); deletes.add(item); });
                continue;
            }
            if (field.isProfileBacked()) {
                throw new IllegalArgumentException("This field uses your provider profile; update the profile instead of submitting a duplicate answer");
            }
            // An identical answer is a no-op before value rules run, so historical answers saved under older rules
            // (for example a blank required text) can be re-sent unchanged without a 400.
            if (own.isPresent() && entry.value() != null && entry.value().equals(read(own.get().getValueJson()))
                    && !("RESUBMIT".equals(action) && "REJECTED".equals(own.get().getVerificationStatus()))) {
                continue;
            }
            validateProviderField(userId, assignment, selectedOptionIds, field, entry.value());
            if (own.isPresent()) {
                evidenceGuard.requireEditable("ANSWER",own.get().getSubmissionId(),assignment.getServiceProviderId());
                writes.add(stage(own.get(), assignment, field, entry.value()));
            } else {
                Optional<ProviderCustomFieldSubmission> reused = findReusableSubmission(assignment, field);
                if (reused.isPresent() && !"OVERRIDE".equals(action)
                        && entry.value().equals(read(reused.get().getValueJson()))) continue;
                writes.add(stage(new ProviderCustomFieldSubmission(), assignment, field, entry.value()));
            }
        }

        long revision = assignment.getSubmissionRevision();
        if (writes.isEmpty() && deletes.isEmpty()) {
            return new SubmissionState(providerSubmissions(assignment), revision);
        }
        long expected = expectedRevision != null ? expectedRevision
                : assignmentRepository.lockSubmissionRevision(assignmentId);
        if (assignmentRepository.bumpSubmissionRevision(assignmentId, expected) == 0) {
            throw new com.jobhub.exception.ApiException(org.springframework.http.HttpStatus.PRECONDITION_FAILED,
                    "SUBMISSIONS_CHANGED", "The answers changed since they were read; reload them and retry");
        }
        submissionRepository.deleteAll(deletes);
        try {
            writes.forEach(submissionRepository::save);
            submissionRepository.flush();
        } catch (org.springframework.dao.DataIntegrityViolationException duplicate) {
            throw new ConflictException("The answers changed since they were read; reload them and retry",
                    "SUBMISSIONS_CONFLICT");
        }
        approvalService.refreshProviderApprovals(assignment.getServiceProviderId());
        return new SubmissionState(providerSubmissions(assignment), expected + 1);
    }

    private ProviderCustomFieldSubmission stage(ProviderCustomFieldSubmission submission,
                                                ServiceProviderTypeAssignment assignment,
                                                ServiceCustomField field, JsonNode value) {
        submission.setAssignmentId(assignment.getAssignmentId());
        submission.setFieldId(field.getFieldId());
        submission.setProviderId(assignment.getServiceProviderId());
        submission.setServiceProviderTypeId(assignment.getServiceProviderTypeId());
        submission.setReusableCode(field.getCode());
        submission.setReusableFieldType(field.getFieldType());
        submission.setReuseScope(normalizedReuseScope(field));
        submission.setValueJson(write(value));
        submission.setVerificationStatus(field.isRequiresApproval() ? "PENDING" : "APPROVED");
        submission.setReviewedBy(null);
        submission.setReviewedAt(null);
        submission.setReviewNote(null);
        return submission;
    }

    /** Selected options a field's answer affects; empty for a common field of the registration's own service. */
    private List<ProviderServiceOption> affectedOptions(ServiceProviderTypeAssignment assignment,
                                                        List<ProviderServiceOption> chosen, ServiceCustomField field) {
        if (field.effectiveOptionIds().isEmpty()
                && assignment.getServiceProviderTypeId().equals(field.getServiceProviderTypeId())) {
            return List.of();
        }
        return chosen.stream().filter(o -> field.effectiveOptionIds().isEmpty()
                        ? optionRepository.findById(o.getOptionId())
                            .map(opt -> field.getServiceProviderTypeId().equals(opt.getServiceProviderTypeId()))
                            .orElse(false)
                        : field.effectiveOptionIds().contains(o.getOptionId()))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<ProviderCustomSubmissionResponse> getSubmissions(Long userId, Long assignmentId) {
        return providerSubmissions(ownedAssignment(userId, assignmentId));
    }

    @Transactional(readOnly = true)
    public SubmissionState getSubmissionState(Long userId, Long assignmentId) {
        ServiceProviderTypeAssignment assignment = ownedAssignment(userId, assignmentId);
        return new SubmissionState(providerSubmissions(assignment), assignment.getSubmissionRevision());
    }

    @Transactional(readOnly = true)
    public Page<ProviderCustomSubmissionResponse> reviewQueue(String status, Pageable pageable) {
        String normalized = status.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("PENDING", "APPROVED", "REJECTED").contains(normalized)) {
            throw new IllegalArgumentException("Status must be PENDING, APPROVED or REJECTED");
        }
        return submissionRepository.findAllByVerificationStatus(normalized, pageable)
                .map(this::submissionResponse);
    }

    @Transactional
    public ProviderCustomSubmissionResponse review(
            Long reviewerId, Long submissionId, DocumentReviewRequest request) {
        ProviderCustomFieldSubmission item = submissionRepository.findById(submissionId)
                .orElseThrow(() -> new ResourceNotFoundException("Provider submission not found"));
        var evidenceAssignment=assignmentRepository.findById(item.getAssignmentId()).orElseThrow(() -> new ResourceNotFoundException("Provider assignment not found"));
        evidenceGuard.requireEditable("ANSWER",submissionId,evidenceAssignment.getServiceProviderId());
        ServiceCustomField field = fieldRepository.findById(item.getFieldId())
                .orElseThrow(() -> new ResourceNotFoundException("Custom field not found"));
        if (!field.isRequiresApproval()) {
            throw new IllegalArgumentException("This field does not require admin approval");
        }
        String previousReview=item.getVerificationStatus();
        item.setVerificationStatus(request.status().trim().toUpperCase(Locale.ROOT));
        item.setReviewedBy(reviewerId);
        item.setReviewedAt(LocalDateTime.now());
        item.setReviewNote(trim(request.rejectionReason()));
        item = submissionRepository.save(item);
        ServiceProviderTypeAssignment assignment = assignmentRepository.findById(item.getAssignmentId())
                .orElseThrow(() -> new ResourceNotFoundException("Provider service not found"));
        approvalService.refreshProviderApprovals(assignment.getServiceProviderId());
        if(notices!=null && !Objects.equals(previousReview,item.getVerificationStatus()))notices.providerId(assignment.getServiceProviderId(),"EVIDENCE_REVIEW_UPDATED","ANSWER",submissionId,"answer:"+submissionId+":"+item.getReviewedAt(),Map.of("status",item.getVerificationStatus(),"assignmentId",assignment.getAssignmentId().toString()));
        return submissionResponse(item);
    }

    private void validateProviderField(Long userId, ServiceProviderTypeAssignment assignment,
                                       Set<Long> selectedOptionIds,
                                       ServiceCustomField field, JsonNode value) {
        boolean sharedField = selectedOptionIds.stream().anyMatch(id ->
                field.appliesToOptions(Set.of(id))
                        && optionRepository.findByOptionIdAndServiceProviderTypeId(id, assignment.getServiceProviderTypeId())
                            .filter(o -> !field.effectiveOptionIds().isEmpty()
                                    || field.getServiceProviderTypeId().equals(o.getServiceProviderTypeId())).isPresent());
        if ((!assignment.getServiceProviderTypeId().equals(field.getServiceProviderTypeId()) && !sharedField)
                || !PROVIDER_REQUIREMENT.equals(field.getScope())
                || !"ACTIVE".equals(field.getStatus())) {
            throw new IllegalArgumentException("Custom field is not available for this provider service");
        }
        if (!field.appliesToOptions(selectedOptionIds)) {
            throw new IllegalArgumentException("Select the related service option before submitting this field");
        }
        if (field.isProfileBacked()) {
            throw new IllegalArgumentException("This field uses your provider profile; update the profile instead of submitting a duplicate answer");
        }
        validateValue(userId, field, value);
    }

    private void validateValue(Long userId, ServiceCustomField field, JsonNode value) {
        if (value == null || value.isNull()) {
            throw new IllegalArgumentException(field.getLabel() + " cannot be null");
        }
        switch (field.getFieldType()) {
            case "NUMBER" -> { if (!value.isNumber()) invalidType(field); }
            case "BOOLEAN" -> { if (!value.isBoolean()) invalidType(field); }
            case "MULTI_SELECT" -> {
                if (!value.isArray()) invalidType(field);
                if (field.isRequired() && value.isEmpty()) {
                    throw new IllegalArgumentException(field.getLabel() + " requires at least one selection");
                }
                Set<JsonNode> seen = new HashSet<>();
                value.forEach(item -> {
                    if (!seen.add(item)) throw new IllegalArgumentException(field.getLabel() + " contains a duplicate selection");
                });
            }
            case "IMAGE_UPLOAD", "DOCUMENT_UPLOAD", "FILE_UPLOAD" -> validateFiles(userId, field, value);
            default -> {
                if (!value.isTextual()) invalidType(field);
                if (field.isRequired() && value.asText().isBlank()) {
                    throw new IllegalArgumentException(field.getLabel() + " is required");
                }
            }
        }
        if (Set.of("SELECT", "MULTI_SELECT").contains(field.getFieldType())) {
            JsonNode choices = read(field.getOptionsJson());
            List<JsonNode> selected = new ArrayList<>();
            if ("SELECT".equals(field.getFieldType())) selected.add(value);
            else value.forEach(selected::add);
            for (JsonNode selection : selected) {
                if (!DynamicFieldChoices.contains(choices, selection)) {
                    throw new IllegalArgumentException("Select a configured choice for " + field.getLabel());
                }
            }
        }
    }

    private void validateFiles(Long userId, ServiceCustomField field, JsonNode value) {
        JsonNode files = value.isArray() ? value : value.get("files");
        if (files == null || !files.isArray()) invalidType(field);
        int size = files.size();
        int minimum = field.getMinimumFiles() == null ? (field.isRequired() ? 1 : 0)
                : field.getMinimumFiles();
        if (size < minimum || field.getMaximumFiles() != null && size > field.getMaximumFiles()) {
            throw new IllegalArgumentException(field.getLabel() + " requires between " + minimum
                    + " and " + field.getMaximumFiles() + " files");
        }
        files.forEach(file -> {
            JsonNode key = file.isTextual() ? file : file.get("key");
            if (key == null || !key.isTextual() || key.asText().isBlank()) {
                throw new IllegalArgumentException("Every uploaded file requires an S3 key");
            }
            if (!key.asText().startsWith("providers/" + userId + "/")) {
                throw new IllegalArgumentException("Uploaded file does not belong to this provider");
            }
        });
    }

    private void invalidType(ServiceCustomField field) {
        throw new IllegalArgumentException("Invalid value for " + field.getLabel());
    }

    private ValidatedDefinition validateDefinition(
            Long serviceTypeId, ServiceCustomField existing, ServiceCustomFieldRequest request) {
        String scope = normalizeScope(request.scope());
        String fieldType = request.fieldType().trim().toUpperCase(Locale.ROOT);
        ProviderProfileFields.validate(request, scope, fieldType);
        // Conditional fields may be public and searchable: providers whose condition is not met
        // have no value for the field, so a filter on it excludes them.
        if ((request.customerVisible() || request.searchable()) && !PROVIDER_REQUIREMENT.equals(scope)) {
            throw new IllegalArgumentException("Customer-visible fields must be provider requirements");
        }
        if (request.searchable() && !Set.of("SELECT", "MULTI_SELECT", "NUMBER", "BOOLEAN").contains(fieldType)) {
            throw new IllegalArgumentException(fieldType + " fields are display-only and cannot be searchable");
        }
        if (request.searchable() && !request.customerVisible()) {
            throw new IllegalArgumentException("Searchable fields must be customer visible");
        }
        String expectedOperator = "NUMBER".equals(fieldType) ? "RANGE"
                : "BOOLEAN".equals(fieldType) ? "EQUALS" : "IN";
        if (request.filterOperator() != null
                && (!request.searchable() || !expectedOperator.equals(request.filterOperator()))) {
            throw new IllegalArgumentException("Invalid filter operator for this field type");
        }
        if (!FIELD_TYPES.contains(fieldType)) {
            throw new IllegalArgumentException("Unsupported custom field type");
        }
        Set<Long> optionIds = requestedOptionIds(request);
        for (Long optionId : optionIds) {
            ServiceOption option = optionRepository.findByOptionIdAndServiceProviderTypeId(optionId, serviceTypeId)
                    .or(() -> existing != null && existing.effectiveOptionIds().contains(optionId)
                            ? optionRepository.findById(optionId) : Optional.empty())
                    .orElseThrow(() -> new IllegalArgumentException("Service option is invalid"));
            if (!"ACTIVE".equals(option.getStatus())) {
                throw new IllegalArgumentException("Service option must be active");
            }
        }
        boolean upload = fieldType.endsWith("UPLOAD");
        if (upload) {
            int minimum = request.minimumFiles() == null ? (request.required() ? 1 : 0)
                    : request.minimumFiles();
            int maximum = request.maximumFiles() == null ? 1 : request.maximumFiles();
            if (maximum < minimum) {
                throw new IllegalArgumentException("Maximum files cannot be below minimum files");
            }
        }
        if (Set.of("SELECT", "MULTI_SELECT").contains(fieldType)) {
            DynamicFieldChoices.validateDefinition(request.options());
        }
        DynamicFieldChoices.validateDefault(fieldType, request.options(), request.defaultValue(),
                "PROVIDER_PROFILE".equals(request.valueSource()));
        String reuseScope = request.reuseScope() == null || request.reuseScope().isBlank()
                ? "ASSIGNMENT" : request.reuseScope().trim().toUpperCase(Locale.ROOT);
        if (!REUSE_SCOPES.contains(reuseScope)) {
            throw new IllegalArgumentException(
                    "Reuse scope must be ASSIGNMENT, SERVICE or PROVIDER");
        }
        if (BOOKING_FIELD.equals(scope) && !"ASSIGNMENT".equals(reuseScope)) {
            throw new IllegalArgumentException("Booking fields must use ASSIGNMENT reuse scope");
        }
        return new ValidatedDefinition(scope, normalizeCode(request.code()), fieldType, reuseScope, optionIds);
    }

    private void apply(ServiceCustomField item, ServiceCustomFieldRequest request,
                       ValidatedDefinition definition) {
        item.setOptionIds(new LinkedHashSet<>(definition.optionIds()));
        item.setOptionId(definition.optionIds().size() == 1
                ? definition.optionIds().iterator().next() : null);
        item.setScope(definition.scope());
        item.setReuseScope(definition.reuseScope());
        item.setCode(definition.code());
        item.setLabel(request.label().trim());
        item.setDescription(trim(request.description()));
        item.setFieldType(definition.fieldType());
        item.setRequired(request.required());
        item.setRequiresApproval(PROVIDER_REQUIREMENT.equals(definition.scope())
                && request.requiresApproval());
        item.setMinimumFiles(request.minimumFiles());
        item.setMaximumFiles(request.maximumFiles());
        item.setMaximumFileSizeMb(request.maximumFileSizeMb());
        item.setAllowedFileTypesJson(write(request.allowedFileTypes()));
        item.setOptionsJson(write(request.options()));
        item.setDefaultValueJson(write(request.defaultValue()));
        item.setConditionJson(write(request.condition()));
        item.setDisplayOrder(request.displayOrder() == null ? 0 : request.displayOrder());
        item.setIconJson(write(request.icon()));
        item.setValueSource(request.valueSource() == null ? "MANUAL" : request.valueSource());
        item.setProfileField(request.profileField());
        item.setCustomerVisible(request.customerVisible());
        item.setSearchable(request.searchable());
        item.setFilterOperator(!request.searchable() ? null : "NUMBER".equals(definition.fieldType())
                ? "RANGE" : "BOOLEAN".equals(definition.fieldType()) ? "EQUALS" : "IN");
    }

    private List<ProviderCustomSubmissionResponse> providerSubmissions(
            ServiceProviderTypeAssignment assignment) {
        List<ProviderCustomFieldSubmission> exact = submissionRepository
                .findAllByAssignmentId(assignment.getAssignmentId());
        Map<Long, ProviderCustomFieldSubmission> byField = new HashMap<>();
        exact.forEach(item -> byField.put(item.getFieldId(), item));
        Set<Long> selectedOptions = providerOptionRepository
                .findAllByAssignmentId(assignment.getAssignmentId()).stream()
                .map(ProviderServiceOption::getOptionId)
                .collect(java.util.stream.Collectors.toSet());
        Map<Long, ServiceCustomField> definitions = new LinkedHashMap<>();
        fieldRepository
                .findAllByServiceProviderTypeIdAndScopeAndStatusOrderByDisplayOrderAscLabelAsc(
                        assignment.getServiceProviderTypeId(), PROVIDER_REQUIREMENT, "ACTIVE")
                .stream().filter(field -> field.effectiveOptionIds().isEmpty())
                .forEach(field -> definitions.put(field.getFieldId(), field));
        for (Long optionId : selectedOptions) {
            Long owner = configurationServiceTypeId(assignment.getServiceProviderTypeId(), optionId);
            fieldRepository.findAllByServiceProviderTypeIdAndScopeAndStatusOrderByDisplayOrderAscLabelAsc(
                            owner, PROVIDER_REQUIREMENT, "ACTIVE").stream()
                    .filter(field -> field.appliesToOptions(Set.of(optionId)))
                    .forEach(field -> definitions.put(field.getFieldId(), field));
            fieldRepository.findSharedForOption(optionId).stream()
                    .filter(f -> PROVIDER_REQUIREMENT.equals(f.getScope()) && "ACTIVE".equals(f.getStatus())
                            && f.appliesToOptions(Set.of(optionId)))
                    .forEach(f -> definitions.put(f.getFieldId(), f));
        }
        List<ServiceCustomField> fields = List.copyOf(definitions.values());
        List<ProviderCustomSubmissionResponse> result = new ArrayList<>();
        for (ServiceCustomField field : fields) {
            ProviderCustomFieldSubmission own = byField.remove(field.getFieldId());
            if (field.isProfileBacked()) {
                var resolved = profileFields.resolve(assignment.getServiceProviderId(), field);
                result.add(new ProviderCustomSubmissionResponse(null, assignment.getAssignmentId(), field.getFieldId(),
                        field.getCode(), field.getLabel(), resolved.value(), resolved.status(), null, null, null,
                        normalizedReuseScope(field), false, null, "PROVIDER_PROFILE", field.getProfileField(), true));
                continue;
            }
            if (own != null) {
                result.add(submissionResponse(own, field, false,
                        assignment.getAssignmentId(), own.getAssignmentId()));
                continue;
            }
            findReusableSubmission(assignment, field).ifPresent(source ->
                    result.add(submissionResponse(source, field, true,
                            assignment.getAssignmentId(), source.getAssignmentId())));
        }
        byField.values().stream().map(this::submissionResponse).forEach(result::add);
        return result;
    }

    private ProviderCustomSubmissionResponse submissionResponse(ProviderCustomFieldSubmission item) {
        ServiceCustomField field = fieldRepository.findById(item.getFieldId()).orElse(null);
        return submissionResponse(item, field, false,
                item.getAssignmentId(), item.getAssignmentId());
    }

    private ProviderCustomSubmissionResponse submissionResponse(
            ProviderCustomFieldSubmission item, ServiceCustomField targetField,
            boolean reused, Long targetAssignmentId, Long sourceAssignmentId) {
        return new ProviderCustomSubmissionResponse(item.getSubmissionId(), targetAssignmentId,
                targetField == null ? item.getFieldId() : targetField.getFieldId(),
                targetField == null ? null : targetField.getCode(),
                targetField == null ? null : targetField.getLabel(), read(item.getValueJson()),
                item.getVerificationStatus(), item.getReviewedBy(), item.getReviewedAt(), item.getReviewNote(),
                targetField == null ? normalizedReuseScope(item) : normalizedReuseScope(targetField),
                reused, sourceAssignmentId, targetField == null ? "MANUAL" : targetField.effectiveValueSource(),
                targetField == null ? null : targetField.getProfileField(), targetField != null && targetField.isProfileBacked());
    }

    private ServiceCustomFieldResponse response(ServiceCustomField item) {
        return new ServiceCustomFieldResponse(item.getFieldId(), item.getServiceProviderTypeId(),
                item.getOptionId(), List.copyOf(item.effectiveOptionIds()), item.getScope(), normalizedReuseScope(item), item.getCode(), item.getLabel(),
                item.getDescription(), item.getFieldType(), item.isRequired(),
                item.isRequiresApproval(), item.getMinimumFiles(), item.getMaximumFiles(),
                item.getMaximumFileSizeMb(), readStringList(item.getAllowedFileTypesJson()),
                read(item.getOptionsJson()), read(item.getConditionJson()), item.getDisplayOrder(),
                item.getVersion(), item.getStatus(), item.isCustomerVisible(), item.isSearchable(), item.getFilterOperator(),
                readIcon(item.getIconJson()), item.effectiveValueSource(), item.getProfileField(),
                read(item.getDefaultValueJson()));
    }

    private ServiceMediaPayload readIcon(String value) {
        if (value == null) return null;
        try { return objectMapper.readValue(value, ServiceMediaPayload.class); }
        catch (JsonProcessingException exception) { throw new IllegalStateException("Stored field icon is invalid", exception); }
    }

    /** Resolves exact answers before reusable answers; callers must allowlist public fields. */
    @Transactional(readOnly = true)
    public List<ProviderCustomSubmissionResponse> resolvedProviderAnswers(ServiceProviderTypeAssignment assignment) {
        return providerSubmissions(assignment);
    }

    private ServiceProviderTypeAssignment ownedAssignment(Long userId, Long assignmentId) {
        ServiceProvider provider = profileService.findByUserId(userId);
        return assignmentRepository.findByAssignmentIdAndServiceProviderId(
                        assignmentId, provider.getServiceProviderId())
                .orElseThrow(() -> new ResourceNotFoundException("Provider service not found"));
    }

    private ServiceProviderType requireType(Long id) {
        return typeRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Service type not found"));
    }

    private ServiceCustomField requireField(Long serviceTypeId, Long fieldId) {
        var own = fieldRepository.findByFieldIdAndServiceProviderTypeId(fieldId, serviceTypeId);
        if (own.isPresent()) return own.get();
        var shared = fieldRepository.findById(fieldId)
                .orElseThrow(() -> new ResourceNotFoundException("Custom field not found"));
        boolean linked = shared.effectiveOptionIds().stream().anyMatch(id -> optionRepository
                .findByOptionIdAndServiceProviderTypeId(id, serviceTypeId)
                .isPresent());
        if (!linked) throw new ResourceNotFoundException("Custom field not found");
        return shared;
    }

    public Long configurationServiceTypeId(Long serviceTypeId, Long optionId) {
        return optionRepository.findByOptionIdAndServiceProviderTypeId(optionId, serviceTypeId)
                .map(ServiceOption::getServiceProviderTypeId)
                .orElseThrow(() -> new IllegalArgumentException("Service option is invalid"));
    }

    private Long definitionServiceTypeId(Long serviceTypeId, ServiceCustomFieldRequest request) {
        Set<Long> owners = requestedOptionIds(request).stream()
                .map(id -> configurationServiceTypeId(serviceTypeId, id))
                .collect(java.util.stream.Collectors.toSet());
        if (owners.size() > 1) throw new IllegalArgumentException(
                "Configure options with different configuration owners separately");
        return owners.isEmpty() ? serviceTypeId : owners.iterator().next();
    }

    private String normalizeScope(String value) {
        String result = value.trim().toUpperCase(Locale.ROOT);
        if (!SCOPES.contains(result)) throw new IllegalArgumentException("Invalid field scope");
        return result;
    }

    private String normalizeCode(String value) {
        String result = value.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_");
        if (result.isBlank()) throw new IllegalArgumentException("Field code is invalid");
        return result;
    }

    private String write(Object value) {
        if (value == null) return null;
        try { return objectMapper.writeValueAsString(value); }
        catch (JsonProcessingException exception) { throw new IllegalArgumentException("Invalid JSON value"); }
    }

    private JsonNode read(String value) {
        if (value == null) return null;
        try { return objectMapper.readTree(value); }
        catch (JsonProcessingException exception) { throw new IllegalStateException("Stored JSON is invalid"); }
    }

    private List<String> readStringList(String value) {
        JsonNode node = read(value);
        if (node == null || !node.isArray()) return List.of();
        List<String> result = new ArrayList<>();
        node.forEach(item -> result.add(item.asText()));
        return result;
    }

    private String trim(String value) { return value == null || value.isBlank() ? null : value.trim(); }

    private Optional<ProviderCustomFieldSubmission> findReusableSubmission(
            ServiceProviderTypeAssignment assignment, ServiceCustomField field) {
        String reuseScope = normalizedReuseScope(field);
        return submissionRepository
                .findAllByProviderIdAndReusableCodeAndVerificationStatusOrderByUpdatedAtDesc(
                        assignment.getServiceProviderId(), field.getCode(), "APPROVED")
                .stream()
                .filter(item -> field.getFieldType().equals(item.getReusableFieldType()))
                .filter(item -> field.getFieldId().equals(item.getFieldId())
                        || !"ASSIGNMENT".equals(reuseScope) && ("PROVIDER".equals(reuseScope)
                        || assignment.getServiceProviderTypeId().equals(item.getServiceProviderTypeId())))
                .findFirst();
    }

    private void synchronizeExistingSubmissionIdentity(ServiceCustomField field) {
        List<ProviderCustomFieldSubmission> submissions = submissionRepository
                .findAllByFieldId(field.getFieldId());
        for (ProviderCustomFieldSubmission submission : submissions) {
            ServiceProviderTypeAssignment assignment = assignmentRepository
                    .findById(submission.getAssignmentId()).orElse(null);
            if (assignment == null) continue;
            submission.setProviderId(assignment.getServiceProviderId());
            submission.setServiceProviderTypeId(assignment.getServiceProviderTypeId());
            submission.setReusableCode(field.getCode());
            submission.setReusableFieldType(field.getFieldType());
            submission.setReuseScope(normalizedReuseScope(field));
        }
        submissionRepository.saveAll(submissions);
    }

    private void refreshProfileAssignments(Long serviceTypeId) {
        assignmentRepository.findAllByServiceProviderTypeId(serviceTypeId).stream()
                .map(ServiceProviderTypeAssignment::getServiceProviderId).distinct()
                .forEach(approvalService::refreshProviderApprovals);
    }

    private void refreshSharedOptionProviders(ServiceCustomField field) {
        if (!PROVIDER_REQUIREMENT.equals(field.getScope())) return;
        Set<Long> optionIds = field.effectiveOptionIds();
        if (optionIds.isEmpty()) optionIds = optionRepository
                .findAllByServiceProviderTypeIdOrderByDisplayOrderAscNameAsc(field.getServiceProviderTypeId()).stream()
                .filter(o -> field.getServiceProviderTypeId().equals(o.getServiceProviderTypeId()))
                .map(ServiceOption::getOptionId).collect(java.util.stream.Collectors.toSet());
        if (optionIds.isEmpty()) return;
        providerOptionRepository.findAllByOptionIdIn(optionIds).stream()
                .map(item -> assignmentRepository.findById(item.getAssignmentId()))
                .flatMap(Optional::stream).map(ServiceProviderTypeAssignment::getServiceProviderId).distinct()
                .forEach(approvalService::refreshProviderApprovals);
    }

    private String normalizedReuseScope(ServiceCustomField field) {
        return field.getReuseScope() == null ? "ASSIGNMENT" : field.getReuseScope();
    }

    private String normalizedReuseScope(ProviderCustomFieldSubmission submission) {
        return submission.getReuseScope() == null ? "ASSIGNMENT" : submission.getReuseScope();
    }

    private Set<Long> requestedOptionIds(ServiceCustomFieldRequest request) {
        if (request.optionId() != null && request.optionIds() != null) {
            throw new IllegalArgumentException("Provide optionIds or optionId, not both");
        }
        List<Long> ids = request.optionIds() != null ? request.optionIds()
                : request.optionId() == null ? List.of() : List.of(request.optionId());
        Set<Long> result = new LinkedHashSet<>(ids);
        if (result.size() != ids.size() || result.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new IllegalArgumentException("Option IDs must be positive and unique");
        }
        return result;
    }

    private void validateUniqueCode(Long serviceTypeId, Long fieldId, ValidatedDefinition definition) {
        boolean conflict = fieldRepository.findAllByServiceProviderTypeIdOrderByDisplayOrderAscLabelAsc(serviceTypeId)
                .stream().filter(field -> !Objects.equals(fieldId, field.getFieldId()))
                .filter(field -> definition.scope().equals(field.getScope())
                        && definition.code().equalsIgnoreCase(field.getCode()))
                .anyMatch(field -> field.effectiveOptionIds().isEmpty() || definition.optionIds().isEmpty()
                        || field.effectiveOptionIds().stream().anyMatch(definition.optionIds()::contains));
        if (conflict) throw new ConflictException("Custom field code already exists for these options");
    }

    /**
     * Fields of different owner services can apply to the same shared option, and condition lookup is by code, so a
     * code must be unique among every field of each target option. Checked on create, and on update only when the
     * code or option set changes, so existing catalog rows stay editable.
     */
    private void validateSharedCode(ServiceCustomField existing, ValidatedDefinition definition) {
        if (existing != null && definition.code().equalsIgnoreCase(existing.getCode())
                && definition.optionIds().equals(existing.effectiveOptionIds())) return;
        for (Long optionId : definition.optionIds()) {
            boolean taken = fieldRepository.findSharedForOption(optionId).stream()
                    .filter(f -> existing == null || !existing.getFieldId().equals(f.getFieldId()))
                    .anyMatch(f -> definition.scope().equals(f.getScope())
                            && definition.code().equalsIgnoreCase(f.getCode()));
            if (taken) throw new ConflictException("Another field on this shared option already uses this code");
        }
    }

    /**
     * Validates a new or changed provider-requirement condition. An unchanged stored condition is left alone, so
     * legacy conditions keep their current runtime evaluation. Booking-field conditions are not checked here.
     */
    private void validateCondition(Long ownerTypeId, ServiceCustomField existing,
                                   ServiceCustomFieldRequest request, ValidatedDefinition definition) {
        JsonNode condition = request.condition();
        if (condition == null || condition.isNull()) return;
        if (existing != null && condition.equals(read(existing.getConditionJson()))) return;
        if (!PROVIDER_REQUIREMENT.equals(definition.scope())) return;
        if (!condition.isObject()) throw new IllegalArgumentException("Condition must be an object");
        JsonNode operator = condition.get("operator");
        if (operator != null && !operator.isNull()
                && !(operator.isTextual() && Set.of("EQUALS", "NOT_EQUALS").contains(operator.asText()))) {
            throw new IllegalArgumentException("Condition operator must be EQUALS or NOT_EQUALS");
        }
        JsonNode code = condition.get("fieldCode");
        if (code == null || !code.isTextual() || code.asText().isBlank()) {
            throw new IllegalArgumentException("Condition fieldCode is required");
        }
        if (code.asText().equals(definition.code())) {
            throw new IllegalArgumentException("A field cannot depend on itself");
        }
        JsonNode expected = condition.get("value");
        if (expected == null || expected.isNull()) {
            throw new IllegalArgumentException("Condition value is required");
        }
        List<ServiceCustomField> pool = conditionPool(ownerTypeId, definition.optionIds(), existing);
        List<ServiceCustomField> controllers = pool.stream()
                .filter(f -> code.asText().equals(f.getCode())).toList();
        if (controllers.isEmpty()) {
            throw new IllegalArgumentException("Condition fieldCode does not match an active requirement for these options");
        }
        if (controllers.size() > 1) {
            throw new IllegalArgumentException("Condition fieldCode matches more than one requirement");
        }
        ServiceCustomField controller = controllers.get(0);
        if (!conditionValueMatches(controller, expected)) {
            throw new IllegalArgumentException("Condition value does not match the type or choices of " + controller.getCode());
        }
        Set<String> visited = new HashSet<>();
        ServiceCustomField current = controller;
        while (current != null && visited.add(current.getCode())) {
            JsonNode next = read(current.getConditionJson());
            String nextCode = next == null ? "" : next.path("fieldCode").asText("");
            if (nextCode.isBlank()) break;
            if (nextCode.equals(definition.code())) {
                throw new IllegalArgumentException("Condition creates a dependency cycle");
            }
            current = pool.stream().filter(f -> nextCode.equals(f.getCode())).findFirst().orElse(null);
        }
    }

    /** Active provider requirements that can be in the same assignment schema as a field with these options. */
    private List<ServiceCustomField> conditionPool(Long ownerTypeId, Set<Long> optionIds, ServiceCustomField existing) {
        Map<Long, ServiceCustomField> pool = new LinkedHashMap<>();
        fieldRepository.findAllByServiceProviderTypeIdOrderByDisplayOrderAscLabelAsc(ownerTypeId).stream()
                .filter(f -> f.effectiveOptionIds().isEmpty() || optionIds.isEmpty()
                        || f.effectiveOptionIds().stream().anyMatch(optionIds::contains))
                .forEach(f -> pool.put(f.getFieldId(), f));
        Set<Long> options = optionIds.isEmpty()
                ? optionRepository.findAllByServiceProviderTypeIdOrderByDisplayOrderAscNameAsc(ownerTypeId).stream()
                    .map(ServiceOption::getOptionId).collect(java.util.stream.Collectors.toSet())
                : optionIds;
        options.forEach(id -> fieldRepository.findSharedForOption(id).forEach(f -> pool.put(f.getFieldId(), f)));
        return pool.values().stream()
                .filter(f -> PROVIDER_REQUIREMENT.equals(f.getScope()) && "ACTIVE".equals(f.getStatus()))
                .filter(f -> existing == null || !existing.getFieldId().equals(f.getFieldId()))
                .toList();
    }

    private boolean conditionValueMatches(ServiceCustomField controller, JsonNode expected) {
        return switch (controller.getFieldType()) {
            case "BOOLEAN" -> expected.isBoolean();
            case "NUMBER" -> expected.isNumber();
            case "SELECT" -> DynamicFieldChoices.contains(read(controller.getOptionsJson()), expected);
            case "MULTI_SELECT" -> {
                if (!expected.isArray()) yield false;
                JsonNode choices = read(controller.getOptionsJson());
                Set<JsonNode> seen = new HashSet<>();
                for (JsonNode item : expected) {
                    if (!DynamicFieldChoices.contains(choices, item) || !seen.add(item)) yield false;
                }
                yield true;
            }
            case "IMAGE_UPLOAD", "DOCUMENT_UPLOAD", "FILE_UPLOAD" -> false;
            default -> expected.isTextual();
        };
    }

    private record ValidatedDefinition(
            String scope, String code, String fieldType, String reuseScope, Set<Long> optionIds) {}
}
