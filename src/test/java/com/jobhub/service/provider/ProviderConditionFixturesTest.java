package com.jobhub.service.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobhub.dto.provider.ServiceCustomFieldRequest;
import com.jobhub.entity.provider.*;
import com.jobhub.repository.provider.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.InputStream;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Runs src/test/resources/fixtures/provider-conditions.json, the fixture set shared with the frontend. */
@ExtendWith(MockitoExtension.class)
class ProviderConditionFixturesTest {
    @Mock ServiceProviderTypeAssignmentRepository assignmentRepository;
    @Mock ServiceTypeDocumentRequirementRepository requirementRepository;
    @Mock ServiceProviderDocumentRepository documentRepository;
    @Mock ServiceProviderTypeRepository typeRepository;
    @Mock ServiceTypeSkillRepository skillRepository;
    @Mock ProviderServiceSkillRepository providerSkillRepository;
    @Mock ProviderProfessionalCertificateRepository certificateRepository;
    @Mock ProviderEducationQualificationRepository educationRepository;
    @Mock ServiceProviderAvailabilityRepository availabilityRepository;
    @Mock ServiceProviderServiceAreaRepository serviceAreaRepository;
    @Mock ProviderServiceOptionRepository providerOptionRepository;
    @Mock ServiceOptionRepository optionRepository;
    @Mock ServiceCustomFieldRepository customFieldRepository;
    @Mock ProviderCustomFieldSubmissionRepository customSubmissionRepository;
    @Spy ObjectMapper objectMapper = new ObjectMapper();
    @Mock ProviderProfileFields profileFields;
    @InjectMocks ProviderServiceApprovalService approvals;

    @Mock ProviderProfileService profileService;
    @Mock ServiceSetupService serviceSetupService;

    private JsonNode fixtures() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/fixtures/provider-conditions.json")) {
            return objectMapper.readTree(in);
        }
    }

    private Map<String, ServiceCustomField> controllers(JsonNode fixtures) throws Exception {
        Map<String, ServiceCustomField> result = new LinkedHashMap<>();
        long id = 100;
        for (JsonNode c : fixtures.get("controllers")) {
            var f = new ServiceCustomField();
            f.setFieldId(id++); f.setServiceProviderTypeId(1L); f.setScope("PROVIDER_REQUIREMENT"); f.setStatus("ACTIVE");
            f.setCode(c.get("code").asText()); f.setLabel(f.getCode()); f.setFieldType(c.get("fieldType").asText());
            if (c.has("options")) f.setOptionsJson(objectMapper.writeValueAsString(c.get("options")));
            if (c.has("condition")) f.setConditionJson(objectMapper.writeValueAsString(c.get("condition")));
            result.put(f.getCode(), f);
        }
        return result;
    }

    @Test void runtimeEvaluationMatchesEveryFixture() throws Exception {
        JsonNode fixtures = fixtures();
        Map<String, ServiceCustomField> byCode = controllers(fixtures);
        var assignment = new ServiceProviderTypeAssignment(); assignment.setAssignmentId(14L);
        assignment.setServiceProviderId(15L); assignment.setServiceProviderTypeId(1L);
        lenient().when(customSubmissionRepository
                .findAllByProviderIdAndReusableCodeAndVerificationStatusOrderByUpdatedAtDesc(any(), any(), any()))
                .thenReturn(List.of());
        for (JsonNode c : fixtures.get("evaluation")) {
            var dependent = new ServiceCustomField();
            dependent.setFieldId(1L); dependent.setCode("DEPENDENT");
            dependent.setConditionJson(objectMapper.writeValueAsString(c.get("condition")));
            Map<Long, ProviderCustomFieldSubmission> answers = new HashMap<>();
            if (c.has("answer")) {
                var row = new ProviderCustomFieldSubmission();
                row.setValueJson(objectMapper.writeValueAsString(c.get("answer")));
                answers.put(byCode.get(c.get("controller").asText()).getFieldId(), row);
            }
            assertThat(approvals.conditionApplies(assignment, dependent, byCode, answers))
                    .as(c.get("name").asText()).isEqualTo(c.get("applies").asBoolean());
        }
    }

    @Test void definitionValidationMatchesEveryFixture() throws Exception {
        JsonNode fixtures = fixtures();
        List<ServiceCustomField> pool = new ArrayList<>(controllers(fixtures).values());
        var catalog = new ServiceCustomFieldService(objectMapper, typeRepository, optionRepository,
                customFieldRepository, customSubmissionRepository, providerOptionRepository, assignmentRepository,
                profileService, approvals, serviceSetupService, profileFields, mock(ProviderEvidenceLegacyGuard.class));
        when(typeRepository.findById(1L)).thenReturn(Optional.of(new ServiceProviderType()));
        when(customFieldRepository.findAllByServiceProviderTypeIdOrderByDisplayOrderAscLabelAsc(1L)).thenReturn(pool);
        lenient().when(customFieldRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        for (JsonNode c : fixtures.get("definition")) {
            var json = objectMapper.createObjectNode();
            json.put("scope", "PROVIDER_REQUIREMENT").put("code", "NEW_FIELD").put("label", "New field")
                    .put("fieldType", "TEXT").set("condition", c.get("condition"));
            var request = objectMapper.treeToValue(json, ServiceCustomFieldRequest.class);
            String name = c.get("name").asText();
            if (c.get("error").isNull()) {
                assertThatCode(() -> catalog.create(1L, request)).as(name).doesNotThrowAnyException();
            } else {
                assertThatThrownBy(() -> catalog.create(1L, request)).as(name)
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining(c.get("error").asText());
            }
        }
    }

    @Test void ambiguousCodeAcrossOwnersIsRejected() throws Exception {
        var catalog = new ServiceCustomFieldService(objectMapper, typeRepository, optionRepository,
                customFieldRepository, customSubmissionRepository, providerOptionRepository, assignmentRepository,
                profileService, approvals, serviceSetupService, profileFields, mock(ProviderEvidenceLegacyGuard.class));
        var option = new ServiceOption(); option.setOptionId(4L); option.setServiceProviderTypeId(2L); option.setStatus("ACTIVE");
        when(typeRepository.findById(2L)).thenReturn(Optional.of(new ServiceProviderType()));
        when(optionRepository.findByOptionIdAndServiceProviderTypeId(4L, 2L)).thenReturn(Optional.of(option));
        var ride = new ServiceCustomField(); ride.setFieldId(5L); ride.setServiceProviderTypeId(2L);
        ride.setOptionIds(Set.of(4L)); ride.setScope("PROVIDER_REQUIREMENT"); ride.setStatus("ACTIVE");
        ride.setCode("VEHICLE_TYPE"); ride.setFieldType("SELECT"); ride.setOptionsJson("[\"CAR\",\"VAN\"]");
        var caregiver = new ServiceCustomField(); caregiver.setFieldId(7L); caregiver.setServiceProviderTypeId(1L);
        caregiver.setOptionIds(Set.of(4L)); caregiver.setScope("PROVIDER_REQUIREMENT"); caregiver.setStatus("ACTIVE");
        caregiver.setCode("VEHICLE_TYPE"); caregiver.setFieldType("SELECT"); caregiver.setOptionsJson("[\"CAR\",\"VAN\"]");
        when(customFieldRepository.findSharedForOption(4L)).thenReturn(List.of(ride, caregiver));
        var json = objectMapper.readTree("""
                {"scope":"PROVIDER_REQUIREMENT","code":"RAMP","label":"Ramp","fieldType":"BOOLEAN","optionIds":[4],
                 "condition":{"fieldCode":"VEHICLE_TYPE","value":"VAN"}}""");
        assertThatThrownBy(() -> catalog.create(2L, objectMapper.treeToValue(json, ServiceCustomFieldRequest.class)))
                .hasMessageContaining("more than one");
        // The same shared option cannot get a second field with an existing code from another owner either.
        var duplicate = objectMapper.readTree("""
                {"scope":"PROVIDER_REQUIREMENT","code":"VEHICLE_TYPE","label":"Vehicle","fieldType":"TEXT","optionIds":[4]}""");
        assertThatThrownBy(() -> catalog.create(2L, objectMapper.treeToValue(duplicate, ServiceCustomFieldRequest.class)))
                .isInstanceOf(com.jobhub.exception.ConflictException.class);
    }

    @Test void unchangedLegacyConditionIsNotRevalidated() throws Exception {
        var catalog = new ServiceCustomFieldService(objectMapper, typeRepository, optionRepository,
                customFieldRepository, customSubmissionRepository, providerOptionRepository, assignmentRepository,
                profileService, approvals, serviceSetupService, profileFields, mock(ProviderEvidenceLegacyGuard.class));
        var legacy = new ServiceCustomField(); legacy.setFieldId(9L); legacy.setServiceProviderTypeId(1L);
        legacy.setScope("PROVIDER_REQUIREMENT"); legacy.setStatus("ACTIVE"); legacy.setCode("OLD"); legacy.setFieldType("TEXT");
        legacy.setConditionJson("{\"fieldCode\":\"GONE\",\"operator\":\"IN\"}");
        when(customFieldRepository.findByFieldIdAndServiceProviderTypeId(9L, 1L)).thenReturn(Optional.of(legacy));
        when(customFieldRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        var json = objectMapper.readTree("""
                {"scope":"PROVIDER_REQUIREMENT","code":"OLD","label":"Renamed","fieldType":"TEXT",
                 "condition":{"fieldCode":"GONE","operator":"IN"}}""");
        assertThat(catalog.update(1L, 9L, objectMapper.treeToValue(json, ServiceCustomFieldRequest.class)).label())
                .isEqualTo("Renamed");
    }
}
