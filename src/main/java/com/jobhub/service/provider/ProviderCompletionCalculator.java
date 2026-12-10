package com.jobhub.service.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobhub.dto.provider.ProviderOnboardingResponse.OptionProgress;
import com.jobhub.dto.provider.ProviderOnboardingResponse.Outstanding;
import com.jobhub.dto.provider.ProviderOnboardingResponse.ServiceProgress;
import com.jobhub.entity.provider.*;
import com.jobhub.repository.market.MarketRepository;
import com.jobhub.repository.provider.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.stream.Collectors;

import static com.jobhub.dto.provider.ProviderOnboardingResponse.*;

/**
 * Completion summary for every service registration of one provider, read in a fixed number of queries.
 *
 * <p>The original *Completed flags follow exactly the rules of {@link ProviderServiceApprovalService} (approval
 * required where configured, expiry against the server date), so they match what approval refresh decides. The added
 * setup layer uses the same requirement rules but keeps "submitted, awaiting review", "rejected" and "expired" apart
 * from "missing", and checks expiry against the provider's market date. This class only reads; approval refresh is
 * unchanged.</p>
 */
@Service
@RequiredArgsConstructor
public class ProviderCompletionCalculator {
    static final String REQUIREMENT = "PROVIDER_REQUIREMENT";
    private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Colombo");
    private static final List<Long> NONE = List.of(-1L);

    private final ProviderServiceOptionRepository providerOptions;
    private final ServiceOptionRepository options;
    private final ServiceTypeDocumentRequirementRepository documentRequirements;
    private final ServiceProviderDocumentRepository documents;
    private final ServiceTypeSkillRepository skills;
    private final ProviderServiceSkillRepository providerSkills;
    private final ProviderProfessionalCertificateRepository certificates;
    private final ProviderEducationQualificationRepository education;
    private final ServiceProviderAvailabilityRepository availability;
    private final ServiceProviderServiceAreaRepository serviceAreas;
    private final ServiceCustomFieldRepository fields;
    private final ProviderCustomFieldSubmissionRepository submissions;
    private final MarketRepository markets;
    private final ObjectMapper objectMapper;

    @Transactional(readOnly = true)
    public List<ServiceProgress> calculate(ServiceProvider provider, Long activeMarketId,
                                           List<ServiceProviderTypeAssignment> assignments,
                                           Map<Long, ServiceProviderType> types,
                                           Map<Long, String> serviceNames) {
        if (assignments.isEmpty()) return List.of();
        Snapshot s = load(provider, activeMarketId, assignments, types);
        return assignments.stream().map(a -> s.progress(a, serviceNames.get(a.getServiceProviderTypeId()))).toList();
    }

    private Snapshot load(ServiceProvider provider, Long activeMarketId,
                          List<ServiceProviderTypeAssignment> assignments, Map<Long, ServiceProviderType> types) {
        Snapshot s = new Snapshot();
        s.provider = provider;
        s.activeMarketId = activeMarketId;
        s.types = types;
        s.legacyToday = LocalDate.now();
        s.marketToday = LocalDate.now(zone(activeMarketId));
        List<Long> assignmentIds = assignments.stream().map(ServiceProviderTypeAssignment::getAssignmentId).toList();

        providerOptions.findAllByAssignmentIdIn(assignmentIds).forEach(item ->
                s.selected.computeIfAbsent(item.getAssignmentId(), k -> new ArrayList<>()).add(item));
        s.selected.values().forEach(list -> list.sort(Comparator.comparing(ProviderServiceOption::getProviderOptionId)));
        Set<Long> optionIds = s.selected.values().stream().flatMap(List::stream)
                .map(ProviderServiceOption::getOptionId).collect(Collectors.toCollection(TreeSet::new));
        if (!optionIds.isEmpty()) {
            for (Object[] row : options.findCompletionRows(optionIds)) {
                s.catalog.put((Long) row[0], new CatalogOption((Long) row[1], (String) row[2], Boolean.TRUE.equals(row[3])));
            }
            for (Object[] row : options.findServiceLinks(optionIds)) {
                s.links.computeIfAbsent((Long) row[0], k -> new TreeMap<>()).put((Long) row[1], (String) row[2]);
            }
            for (Object[] row : options.findDeliveryModes(optionIds)) {
                s.modes.computeIfAbsent((Long) row[0], k -> new TreeSet<>()).add((String) row[1]);
            }
        }
        Set<Long> typeIds = new TreeSet<>();
        assignments.forEach(a -> typeIds.add(a.getServiceProviderTypeId()));
        s.catalog.values().forEach(o -> { if (o.configurationTypeId() != null) typeIds.add(o.configurationTypeId()); });

        documentRequirements.findAllByServiceProviderTypeIdIn(typeIds).forEach(r ->
                s.documentRequirements.computeIfAbsent(r.getServiceProviderTypeId(), k -> new ArrayList<>()).add(r));
        s.documents = documents.findAllByServiceProviderIdOrderByCreatedAtDesc(provider.getServiceProviderId());
        Set<Long> assignmentTypeIds = assignments.stream().map(ServiceProviderTypeAssignment::getServiceProviderTypeId)
                .collect(Collectors.toSet());
        skills.findAllByServiceProviderTypeIdIn(assignmentTypeIds).forEach(item ->
                s.requiredSkills.computeIfAbsent(item.getServiceProviderTypeId(), k -> new ArrayList<>()).add(item));
        providerSkills.findAllByAssignmentIdIn(assignmentIds).forEach(item ->
                s.skills.computeIfAbsent(item.getAssignmentId(), k -> new ArrayList<>()).add(item));
        certificates.findAllByAssignmentIdInOrderByCreatedAtDesc(assignmentIds).forEach(item ->
                s.certificates.computeIfAbsent(item.getAssignmentId(), k -> new ArrayList<>()).add(item));
        education.findAllByAssignmentIdInOrderByCreatedAtDesc(assignmentIds).forEach(item ->
                s.education.computeIfAbsent(item.getAssignmentId(), k -> new ArrayList<>()).add(item));
        s.weekly.addAll(availability.findAssignmentIdsWithSchedule(assignmentIds, "WEEKLY"));
        for (Object[] row : serviceAreas.findAreaKeys(assignmentIds)) {
            s.areas.add(row[0] + ":" + row[1] + ":" + row[2]);
        }
        fields.findForCompletion(typeIds, optionIds.isEmpty() ? NONE : optionIds).stream()
                .sorted(Comparator.comparing((ServiceCustomField f) -> f.getDisplayOrder() == null ? Integer.MAX_VALUE : f.getDisplayOrder())
                        .thenComparing(f -> f.getLabel() == null ? "" : f.getLabel())
                        .thenComparing(ServiceCustomField::getFieldId))
                .forEach(f -> s.fields.add(f));
        s.submissions = submissions.findAllByProviderIdOrderByUpdatedAtDesc(provider.getServiceProviderId());
        Set<Long> submittedFieldIds = s.submissions.stream().map(ProviderCustomFieldSubmission::getFieldId)
                .collect(Collectors.toSet());
        if (!submittedFieldIds.isEmpty()) s.profileBackedFieldIds.addAll(fields.findProfileBackedIds(submittedFieldIds));
        return s;
    }

    private ZoneId zone(Long marketId) {
        if (marketId == null) return DEFAULT_ZONE;
        return markets.findById(marketId).map(m -> {
            try { return m.getTimezone() == null ? DEFAULT_ZONE : ZoneId.of(m.getTimezone()); }
            catch (DateTimeException invalid) { return DEFAULT_ZONE; }
        }).orElse(DEFAULT_ZONE);
    }

    record CatalogOption(Long configurationTypeId, String status, boolean locationEnabled) {}

    private final class Snapshot {
        ServiceProvider provider;
        Long activeMarketId;
        Map<Long, ServiceProviderType> types;
        LocalDate legacyToday, marketToday;
        final Map<Long, List<ProviderServiceOption>> selected = new HashMap<>();
        final Map<Long, CatalogOption> catalog = new HashMap<>();
        final Map<Long, Map<Long, String>> links = new HashMap<>();
        final Map<Long, Set<String>> modes = new HashMap<>();
        final Map<Long, List<ServiceTypeDocumentRequirement>> documentRequirements = new HashMap<>();
        List<ServiceProviderDocument> documents = List.of();
        final Map<Long, List<ServiceTypeSkill>> requiredSkills = new HashMap<>();
        final Map<Long, List<ProviderServiceSkill>> skills = new HashMap<>();
        final Map<Long, List<ProviderProfessionalCertificate>> certificates = new HashMap<>();
        final Map<Long, List<ProviderEducationQualification>> education = new HashMap<>();
        final Set<Long> weekly = new HashSet<>();
        final Set<String> areas = new HashSet<>();
        final List<ServiceCustomField> fields = new ArrayList<>();
        List<ProviderCustomFieldSubmission> submissions = List.of();
        final Set<Long> profileBackedFieldIds = new HashSet<>();

        ServiceProgress progress(ServiceProviderTypeAssignment a, String serviceName) {
            Long aid = a.getAssignmentId();
            ServiceProviderType type = types.get(a.getServiceProviderTypeId());
            List<ProviderServiceOption> chosen = selected.getOrDefault(aid, List.of());
            Set<Long> chosenIds = chosen.stream().map(ProviderServiceOption::getOptionId)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            Items common = new Items("COMMON");
            Map<Long, Items> perOption = new LinkedHashMap<>();
            chosen.forEach(o -> perOption.put(o.getOptionId(), new Items("OPTION")));

            boolean documentsDone = documents(a, chosenIds, common, perOption);
            boolean skillsDone = skills(a, common);
            boolean certificatesDone = certificates(a, type, common);
            boolean educationDone = education(a, type, common);
            boolean availabilityDone = availability(a, type, chosen, common, perOption);
            boolean areasDone = serviceAreas(a, chosenIds, perOption);
            boolean optionsDone = optionSelection(type, chosen, common);
            boolean fieldsDone = fields(a, chosenIds, common, perOption);

            List<OptionProgress> optionProgress = new ArrayList<>();
            List<Outstanding> commonItems = common.build();
            List<Outstanding> all = new ArrayList<>(commonItems);
            for (ProviderServiceOption o : chosen) {
                List<Outstanding> own = perOption.get(o.getOptionId()).build();
                all.addAll(own);
                List<Outstanding> forState = new ArrayList<>(commonItems);
                forState.addAll(own);
                String state = setupState(forState);
                CatalogOption catalogOption = catalog.get(o.getOptionId());
                List<Long> linked = List.copyOf(links.getOrDefault(o.getOptionId(), Map.of()).keySet());
                optionProgress.add(new OptionProgress(o.getProviderOptionId(), o.getOptionId(), aid,
                        linked.size() > 1 ? aid : null,
                        catalogOption == null ? null : catalogOption.configurationTypeId(), linked, state,
                        o.getVerificationStatus(), o.getAdminStatus(), o.getProviderStatus(), own,
                        actions(a, o, state), RegistrationEditGuard.policy(a, o)));
            }
            return new ServiceProgress(aid, a.getServiceProviderTypeId(), serviceName, documentsDone, skillsDone,
                    certificatesDone, educationDone, availabilityDone, areasDone, optionsDone, fieldsDone,
                    a.getVerificationStatus(), a.getStatus(), setupState(all), commonItems, optionProgress,
                    RegistrationEditGuard.policy(a));
        }

        // ---- documents: provider-wide records, common rows plus rows of the selected options ----
        private boolean documents(ServiceProviderTypeAssignment a, Set<Long> chosenIds, Items common, Map<Long, Items> perOption) {
            List<ServiceTypeDocumentRequirement> rows = new ArrayList<>();
            documentRequirements.getOrDefault(a.getServiceProviderTypeId(), List.of()).stream()
                    .filter(r -> r.getOptionId() == null).forEach(rows::add);
            for (Long optionId : chosenIds) {
                CatalogOption option = catalog.get(optionId);
                if (option == null) continue;
                documentRequirements.getOrDefault(option.configurationTypeId(), List.of()).stream()
                        .filter(r -> optionId.equals(r.getOptionId())).forEach(rows::add);
            }
            List<ServiceTypeDocumentRequirement> applicable = rows.stream()
                    .filter(ServiceTypeDocumentRequirement::isMandatory)
                    .filter(r -> r.getOptionId() == null || chosenIds.contains(r.getOptionId())).toList();
            Set<Long> required = applicable.stream().map(ServiceTypeDocumentRequirement::getDocumentTypeId)
                    .collect(Collectors.toCollection(TreeSet::new));
            boolean done = true;
            for (Long typeId : required) {
                boolean approval = applicable.stream().filter(r -> r.getDocumentTypeId().equals(typeId))
                        .anyMatch(ServiceTypeDocumentRequirement::isRequiresApproval);
                List<ServiceProviderDocument> ofType = documents.stream()
                        .filter(d -> d.getDocumentTypeId().equals(typeId)).toList();
                if (!documentSatisfied(ofType, approval, legacyToday)) done = false;
                if (documentSatisfied(ofType, approval, marketToday)) continue;
                String state;
                List<Long> ids = ofType.isEmpty() ? List.of() : List.of(ofType.get(0).getDocumentId());
                if (ofType.isEmpty()) state = "MISSING";
                else {
                    ServiceProviderDocument latest = ofType.get(0);
                    state = expired(latest.getExpiryDate(), marketToday) ? "EXPIRED"
                            : "REJECTED".equals(latest.getVerificationStatus()) ? "REJECTED" : "SUBMITTED";
                }
                boolean isCommon = applicable.stream().anyMatch(r -> r.getDocumentTypeId().equals(typeId) && r.getOptionId() == null);
                if (isCommon) {
                    common.add("DOCUMENTS", state, i -> { i.documentTypeIds.add(typeId); i.documentIds.addAll(ids); });
                } else {
                    final String itemState = state;
                    final List<Long> itemIds = ids;
                    applicable.stream().filter(r -> r.getDocumentTypeId().equals(typeId))
                            .map(ServiceTypeDocumentRequirement::getOptionId).distinct()
                            .forEach(optionId -> perOption.get(optionId).add("DOCUMENTS", itemState,
                                    i -> { i.documentTypeIds.add(typeId); i.documentIds.addAll(itemIds); }));
                }
            }
            return done;
        }

        private boolean documentSatisfied(List<ServiceProviderDocument> ofType, boolean approval, LocalDate today) {
            return ofType.stream().filter(d -> !expired(d.getExpiryDate(), today))
                    .anyMatch(d -> !approval || "APPROVED".equals(d.getVerificationStatus()));
        }

        // ---- skills, certificates, education: assignment-wide ----
        private boolean skills(ServiceProviderTypeAssignment a, Items common) {
            List<ProviderServiceSkill> mine = skills.getOrDefault(a.getAssignmentId(), List.of());
            boolean done = true;
            List<ServiceTypeSkill> required = requiredSkills.getOrDefault(a.getServiceProviderTypeId(), List.of()).stream()
                    .filter(ServiceTypeSkill::isMandatory).sorted(Comparator.comparing(ServiceTypeSkill::getSkillId)).toList();
            for (ServiceTypeSkill skill : required) {
                List<ProviderServiceSkill> rows = mine.stream().filter(i -> i.getSkillId().equals(skill.getSkillId())).toList();
                if (rows.stream().anyMatch(i -> !skill.isRequiresApproval() || "APPROVED".equals(i.getVerificationStatus()))) continue;
                done = false;
                String state = rows.isEmpty() ? "MISSING"
                        : rows.stream().allMatch(i -> "REJECTED".equals(i.getVerificationStatus())) ? "REJECTED" : "SUBMITTED";
                common.add("SKILLS", state, i -> i.skillIds.add(skill.getSkillId()));
            }
            return done;
        }

        private boolean certificates(ServiceProviderTypeAssignment a, ServiceProviderType type, Items common) {
            if (type == null || !"REQUIRED".equals(type.getCertificateRequirement())) return true;
            List<ProviderProfessionalCertificate> rows = certificates.getOrDefault(a.getAssignmentId(), List.of());
            boolean approval = type.isCertificateRequiresApproval();
            boolean legacy = rows.stream().filter(i -> !expired(i.getExpiryDate(), legacyToday))
                    .anyMatch(i -> !approval || "APPROVED".equals(i.getVerificationStatus()));
            boolean now = rows.stream().filter(i -> !expired(i.getExpiryDate(), marketToday))
                    .anyMatch(i -> !approval || "APPROVED".equals(i.getVerificationStatus()));
            if (!now) {
                List<ProviderProfessionalCertificate> valid = rows.stream()
                        .filter(i -> !expired(i.getExpiryDate(), marketToday)).toList();
                if (rows.isEmpty()) common.add("CERTIFICATES", "MISSING", i -> {});
                else if (valid.isEmpty()) common.add("CERTIFICATES", "EXPIRED", i -> rows.forEach(r -> i.recordIds.add(r.getCertificateId())));
                else qualification(common, "CERTIFICATES", valid.stream().map(r -> new Record(r.getCertificateId(), r.getVerificationStatus())).toList());
            }
            return legacy;
        }

        private boolean education(ServiceProviderTypeAssignment a, ServiceProviderType type, Items common) {
            if (type == null || !"REQUIRED".equals(type.getEducationRequirement())) return true;
            List<ProviderEducationQualification> rows = education.getOrDefault(a.getAssignmentId(), List.of());
            boolean approval = type.isEducationRequiresApproval();
            boolean done = rows.stream().anyMatch(i -> !approval || "APPROVED".equals(i.getVerificationStatus()));
            if (!done) {
                if (rows.isEmpty()) common.add("EDUCATION", "MISSING", i -> {});
                else qualification(common, "EDUCATION", rows.stream().map(r -> new Record(r.getEducationId(), r.getVerificationStatus())).toList());
            }
            return done;
        }

        private record Record(Long id, String status) {}

        private void qualification(Items common, String category, List<Record> rows) {
            List<Record> waiting = rows.stream().filter(r -> !"REJECTED".equals(r.status())).toList();
            List<Record> shown = waiting.isEmpty() ? rows : waiting;
            common.add(category, waiting.isEmpty() ? "REJECTED" : "SUBMITTED", i -> shown.forEach(r -> i.recordIds.add(r.id())));
        }

        // ---- availability: parent schedule, or each option's own schedule ----
        private boolean availability(ServiceProviderTypeAssignment a, ServiceProviderType type,
                                     List<ProviderServiceOption> chosen, Items common, Map<Long, Items> perOption) {
            if (type == null || !type.isAvailabilityEnabled()) return true;
            if (a.isAvailableAnyDay() || weekly.contains(a.getAssignmentId())) return true;
            if (chosen.isEmpty()) {
                common.add("AVAILABILITY", "MISSING", i -> {});
                return false;
            }
            boolean done = true;
            for (ProviderServiceOption o : chosen) {
                if (o.getScheduleAnyDay() != null) continue;
                done = false;
                perOption.get(o.getOptionId()).add("AVAILABILITY", "MISSING", i -> {});
            }
            return done;
        }

        // ---- service areas: each physical delivery mode of each active, location-enabled option ----
        private boolean serviceAreas(ServiceProviderTypeAssignment a, Set<Long> chosenIds, Map<Long, Items> perOption) {
            boolean done = true;
            for (Long optionId : chosenIds) {
                CatalogOption option = catalog.get(optionId);
                if (option == null || !"ACTIVE".equals(option.status()) || !option.locationEnabled()) continue;
                if (!"ACTIVE".equals(links.getOrDefault(optionId, Map.of()).get(a.getServiceProviderTypeId()))) continue;
                List<String> missing = modes.getOrDefault(optionId, Set.of()).stream()
                        .filter(mode -> !"ONLINE".equals(mode))
                        .filter(mode -> !areas.contains(a.getAssignmentId() + ":" + optionId + ":" + mode)).toList();
                if (missing.isEmpty()) continue;
                done = false;
                perOption.get(optionId).add("SERVICE_AREAS", "MISSING", i -> i.deliveryModes.addAll(missing));
            }
            return done;
        }

        // ---- option selection: original flag counts approved options; setup counts selected ones ----
        private boolean optionSelection(ServiceProviderType type, List<ProviderServiceOption> chosen, Items common) {
            if (type == null || !type.isOptionsRequired()) return true;
            int minimum = type.getMinimumOptionSelections() == null ? 1 : type.getMinimumOptionSelections();
            if (chosen.size() < minimum) {
                common.add("OPTION_SELECTION", "MISSING", i -> { i.minimum = minimum; i.selected = chosen.size(); });
            }
            return chosen.stream().filter(o -> "APPROVED".equals(o.getVerificationStatus())).count() >= minimum;
        }

        // ---- dynamic fields ----
        private boolean fields(ServiceProviderTypeAssignment a, Set<Long> chosenIds, Items common, Map<Long, Items> perOption) {
            Long typeId = a.getServiceProviderTypeId();
            Map<Long, ServiceCustomField> definitions = new LinkedHashMap<>();
            Set<Long> commonIds = new HashSet<>();
            fields.stream().filter(f -> typeId.equals(f.getServiceProviderTypeId()) && active(f)
                            && f.effectiveOptionIds().isEmpty())
                    .forEach(f -> { definitions.put(f.getFieldId(), f); commonIds.add(f.getFieldId()); });
            Map<Long, Set<Long>> fieldOptions = new HashMap<>();
            for (Long optionId : chosenIds) {
                CatalogOption option = catalog.get(optionId);
                if (option == null) continue;
                fields.stream().filter(f -> active(f) && f.appliesToOptions(Set.of(optionId))
                                && (Objects.equals(option.configurationTypeId(), f.getServiceProviderTypeId())
                                || optionId.equals(f.getOptionId()) || f.getOptionIds().contains(optionId)))
                        .forEach(f -> {
                            definitions.put(f.getFieldId(), f);
                            fieldOptions.computeIfAbsent(f.getFieldId(), k -> new TreeSet<>()).add(optionId);
                        });
            }
            Map<Long, ProviderCustomFieldSubmission> own = new HashMap<>();
            submissions.stream().filter(i -> a.getAssignmentId().equals(i.getAssignmentId()))
                    .forEach(i -> own.putIfAbsent(i.getFieldId(), i));
            Map<String, ServiceCustomField> byCode = new HashMap<>();
            definitions.values().forEach(f -> byCode.put(f.getCode(), f));

            boolean done = true;
            for (ServiceCustomField field : definitions.values()) {
                if (!field.isRequired() || !field.appliesToOptions(chosenIds)) continue;
                if (!conditionApplies(a, field, byCode, own)) continue;
                String state;
                Long submissionId = null;
                if (field.isProfileBacked()) {
                    state = ProviderProfileFields.resolve(provider, activeMarketId, field).provided() ? null : "MISSING";
                } else {
                    ProviderCustomFieldSubmission mine = own.get(field.getFieldId());
                    if (mine != null) {
                        submissionId = mine.getSubmissionId();
                        state = !field.isRequiresApproval() || "APPROVED".equals(mine.getVerificationStatus()) ? null
                                : "REJECTED".equals(mine.getVerificationStatus()) ? "REJECTED" : "SUBMITTED";
                    } else {
                        state = reusable(a, field).isPresent() ? null : "MISSING";
                    }
                }
                if (state == null) continue;
                done = false;
                Long fieldId = field.getFieldId();
                Long sid = submissionId;
                java.util.function.Consumer<Builder> fill = i -> { i.fieldIds.add(fieldId); if (sid != null) i.submissionIds.add(sid); };
                if (commonIds.contains(fieldId)) common.add("FIELDS", state, fill);
                else {
                    final String itemState = state;
                    fieldOptions.getOrDefault(fieldId, Set.of()).forEach(optionId ->
                            perOption.get(optionId).add("FIELDS", itemState, fill));
                }
            }
            return done;
        }

        private boolean active(ServiceCustomField f) {
            return REQUIREMENT.equals(f.getScope()) && "ACTIVE".equals(f.getStatus());
        }

        private Optional<ProviderCustomFieldSubmission> reusable(ServiceProviderTypeAssignment a, ServiceCustomField field) {
            if (field.isProfileBacked()) return Optional.empty();
            String reuseScope = field.getReuseScope() == null ? "ASSIGNMENT" : field.getReuseScope();
            return submissions.stream()
                    .filter(i -> field.getCode() != null && field.getCode().equals(i.getReusableCode()))
                    .filter(i -> "APPROVED".equals(i.getVerificationStatus()))
                    .filter(i -> !profileBackedFieldIds.contains(i.getFieldId()))
                    .filter(i -> field.getFieldType().equals(i.getReusableFieldType()))
                    .filter(i -> field.getFieldId().equals(i.getFieldId())
                            || !"ASSIGNMENT".equals(reuseScope) && ("PROVIDER".equals(reuseScope)
                            || a.getServiceProviderTypeId().equals(i.getServiceProviderTypeId())))
                    .findFirst();
        }

        private boolean conditionApplies(ServiceProviderTypeAssignment a, ServiceCustomField field,
                                         Map<String, ServiceCustomField> byCode,
                                         Map<Long, ProviderCustomFieldSubmission> own) {
            if (field.getConditionJson() == null || field.getConditionJson().isBlank()) return true;
            try {
                JsonNode condition = objectMapper.readTree(field.getConditionJson());
                String code = condition.path("fieldCode").asText();
                if (code.isBlank()) return true;
                ServiceCustomField parent = byCode.get(code);
                ProviderCustomFieldSubmission submission = parent == null ? null : own.get(parent.getFieldId());
                JsonNode actual;
                if (parent != null && parent.isProfileBacked()) {
                    var resolved = ProviderProfileFields.resolve(provider, activeMarketId, parent);
                    if (!resolved.provided()) return false;
                    actual = resolved.value();
                } else {
                    if (submission == null && parent != null) submission = reusable(a, parent).orElse(null);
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
    }

    static boolean expired(LocalDate expiry, LocalDate today) {
        return expiry != null && expiry.isBefore(today);
    }

    /** INCOMPLETE if anything is missing or expired, else NEEDS_CORRECTION if rejected, else IN_REVIEW if waiting, else COMPLETE. */
    static String setupState(List<Outstanding> items) {
        if (items.stream().anyMatch(i -> "MISSING".equals(i.state()) || "EXPIRED".equals(i.state()))) return INCOMPLETE;
        if (items.stream().anyMatch(i -> "REJECTED".equals(i.state()))) return NEEDS_CORRECTION;
        if (items.stream().anyMatch(i -> "SUBMITTED".equals(i.state()))) return IN_REVIEW;
        return COMPLETE;
    }

    /** Advisory next steps; they grant nothing, and every save still runs its own checks. */
    static List<String> actions(ServiceProviderTypeAssignment a, ProviderServiceOption o, String state) {
        boolean restricted = !"ACTIVE".equals(a.getStatus()) || !"ACTIVE".equals(a.getAdminStatus())
                || "SUSPENDED".equals(o.getAdminStatus()) || "INACTIVE".equals(o.getAdminStatus());
        if (restricted) return List.of("VIEW_STATUS");
        boolean approved = "APPROVED".equals(o.getVerificationStatus())
                && ("APPROVED".equals(o.getAdminStatus()) || "ACTIVE".equals(o.getAdminStatus()));
        List<String> result = new ArrayList<>();
        switch (state) {
            case INCOMPLETE -> result.add("CONTINUE_SETUP");
            case NEEDS_CORRECTION -> result.add("CORRECT");
            case IN_REVIEW -> { result.add("VIEW_STATUS"); if (!approved) result.add("EDIT"); }
            default -> { if (!approved) { result.add("VIEW_STATUS"); result.add("EDIT"); } }
        }
        if (approved) result.add("MANAGE");
        return List.copyOf(result);
    }

    /** Collects outstanding items grouped by category and state. */
    private static final class Items {
        private final String scope;
        private final Map<String, Builder> groups = new LinkedHashMap<>();
        Items(String scope) { this.scope = scope; }

        void add(String category, String state, java.util.function.Consumer<Builder> fill) {
            fill.accept(groups.computeIfAbsent(category + "|" + state, k -> new Builder(category, state)));
        }

        List<Outstanding> build() {
            return groups.values().stream().map(b -> b.build(scope)).toList();
        }
    }

    private static final class Builder {
        final String category, state;
        final Set<Long> fieldIds = new TreeSet<>(), submissionIds = new TreeSet<>(), documentTypeIds = new TreeSet<>(),
                documentIds = new TreeSet<>(), skillIds = new TreeSet<>(), recordIds = new TreeSet<>();
        final Set<String> deliveryModes = new TreeSet<>();
        Integer minimum, selected;
        Builder(String category, String state) { this.category = category; this.state = state; }

        Outstanding build(String scope) {
            boolean f = "FIELDS".equals(category), d = "DOCUMENTS".equals(category);
            boolean q = "CERTIFICATES".equals(category) || "EDUCATION".equals(category);
            return new Outstanding(category, scope, state,
                    f ? List.copyOf(fieldIds) : null, f ? List.copyOf(submissionIds) : null,
                    d ? List.copyOf(documentTypeIds) : null, d ? List.copyOf(documentIds) : null,
                    "SKILLS".equals(category) ? List.copyOf(skillIds) : null, q ? List.copyOf(recordIds) : null,
                    "SERVICE_AREAS".equals(category) ? List.copyOf(deliveryModes) : null, minimum, selected);
        }
    }
}
