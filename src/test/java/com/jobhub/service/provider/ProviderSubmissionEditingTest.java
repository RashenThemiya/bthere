package com.jobhub.service.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobhub.dto.provider.ProviderCustomSubmissionRequest;
import com.jobhub.dto.provider.ProviderCustomSubmissionRequest.Entry;
import com.jobhub.entity.provider.*;
import com.jobhub.exception.ApiException;
import com.jobhub.repository.provider.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

/** Changed-only saves, explicit actions, clearing, revisions, required answers and edit permissions. */
@ExtendWith(MockitoExtension.class)
class ProviderSubmissionEditingTest {
    @Mock ServiceProviderTypeRepository typeRepository;
    @Mock ServiceOptionRepository optionRepository;
    @Mock ServiceCustomFieldRepository fieldRepository;
    @Mock ProviderCustomFieldSubmissionRepository submissionRepository;
    @Mock ProviderServiceOptionRepository providerOptionRepository;
    @Mock ServiceProviderTypeAssignmentRepository assignmentRepository;
    @Mock ProviderProfileService profileService;
    @Mock ProviderServiceApprovalService approvalService;
    @Mock ServiceSetupService serviceSetupService;
    @Mock ProviderProfileFields profileFields;

    final ObjectMapper mapper = new ObjectMapper();
    ServiceCustomFieldService service;
    ServiceProviderTypeAssignment assignment;
    ServiceCustomField plate;

    @BeforeEach void setUp() {
        service = new ServiceCustomFieldService(mapper, typeRepository, optionRepository, fieldRepository,
                submissionRepository, providerOptionRepository, assignmentRepository, profileService,
                approvalService, serviceSetupService, profileFields, mock(ProviderEvidenceLegacyGuard.class));
        var provider = new ServiceProvider(); provider.setServiceProviderId(15L);
        lenient().when(profileService.findByUserId(5L)).thenReturn(provider);
        assignment = new ServiceProviderTypeAssignment();
        assignment.setAssignmentId(14L); assignment.setServiceProviderId(15L); assignment.setServiceProviderTypeId(1L);
        assignment.setStatus("ACTIVE"); assignment.setAdminStatus("ACTIVE"); assignment.setProviderStatus("ACTIVE");
        lenient().when(assignmentRepository.findByAssignmentIdAndServiceProviderId(14L, 15L))
                .thenReturn(Optional.of(assignment));
        lenient().when(assignmentRepository.lockSubmissionRevision(14L)).thenReturn(0L);
        lenient().when(assignmentRepository.bumpSubmissionRevision(eq(14L), anyLong())).thenReturn(1);
        plate = field(25L, "PLATE", "TEXT", true, true);
        lenient().when(fieldRepository.findAllByFieldIdIn(any())).thenAnswer(i -> List.of(plate));
    }

    private ServiceCustomField field(long id, String code, String type, boolean required, boolean approval) {
        var f = new ServiceCustomField();
        f.setFieldId(id); f.setServiceProviderTypeId(1L); f.setScope("PROVIDER_REQUIREMENT"); f.setStatus("ACTIVE");
        f.setCode(code); f.setLabel(code); f.setFieldType(type); f.setRequired(required); f.setRequiresApproval(approval);
        return f;
    }

    private ProviderCustomFieldSubmission own(String json, String status) {
        var row = new ProviderCustomFieldSubmission();
        row.setSubmissionId(70L); row.setAssignmentId(14L); row.setFieldId(25L); row.setValueJson(json);
        row.setVerificationStatus(status); row.setReviewedBy(3L); row.setReviewedAt(LocalDateTime.now());
        row.setReviewNote("checked");
        when(submissionRepository.findByAssignmentIdAndFieldId(14L, 25L)).thenReturn(Optional.of(row));
        return row;
    }

    private ProviderCustomSubmissionRequest put(String value, String action) throws Exception {
        JsonNode node = value == null ? null : mapper.readTree(value);
        return new ProviderCustomSubmissionRequest(List.of(new Entry(25L, node, action)));
    }

    private void assertNothingWritten() {
        verify(submissionRepository, never()).save(any());
        verify(submissionRepository, never()).deleteAll(argThat(rows -> rows.iterator().hasNext()));
        verify(assignmentRepository, never()).bumpSubmissionRevision(any(), anyLong());
        verify(approvalService, never()).refreshProviderApprovals(any());
    }

    @Test void identicalAnswerKeepsVerificationAndReviewMetadata() throws Exception {
        var row = own("\"ABC-1234\"", "APPROVED");
        var state = service.saveSubmissions(5L, 14L, put("\"ABC-1234\"", null), 7L);
        assertNothingWritten();
        assertThat(row.getVerificationStatus()).isEqualTo("APPROVED");
        assertThat(row.getReviewedBy()).isEqualTo(3L);
        assertThat(row.getReviewNote()).isEqualTo("checked");
        assertThat(state.revision()).isZero(); // unchanged revision even with a stale If-Match
    }

    @Test void identicalRejectedAnswerReturnsToReviewOnlyWithResubmit() throws Exception {
        var row = own("\"ABC-1234\"", "REJECTED");
        service.saveSubmissions(5L, 14L, put("\"ABC-1234\"", null), null);
        assertNothingWritten();
        service.saveSubmissions(5L, 14L, put("\"ABC-1234\"", "resubmit"), null);
        assertThat(row.getVerificationStatus()).isEqualTo("PENDING");
        assertThat(row.getReviewNote()).isNull();
        verify(approvalService).refreshProviderApprovals(15L);
    }

    @Test void resubmitOfAnApprovedIdenticalAnswerIsStillANoOp() throws Exception {
        own("\"ABC-1234\"", "APPROVED");
        service.saveSubmissions(5L, 14L, put("\"ABC-1234\"", "RESUBMIT"), null);
        assertNothingWritten();
    }

    @Test void changedAnswerGoesBackToReviewAndBumpsTheRevision() throws Exception {
        var row = own("\"ABC-1234\"", "APPROVED");
        var state = service.saveSubmissions(5L, 14L, put("\"XYZ-9876\"", null), 0L);
        assertThat(row.getValueJson()).isEqualTo("\"XYZ-9876\"");
        assertThat(row.getVerificationStatus()).isEqualTo("PENDING");
        assertThat(row.getReviewedBy()).isNull();
        assertThat(state.revision()).isEqualTo(1L);
        verify(assignmentRepository).bumpSubmissionRevision(14L, 0L);
        verify(approvalService).refreshProviderApprovals(15L);
    }

    @Test void staleRevisionIsRejectedWith412AndNothingIsSaved() throws Exception {
        own("\"ABC-1234\"", "APPROVED");
        when(assignmentRepository.bumpSubmissionRevision(14L, 3L)).thenReturn(0);
        assertThatThrownBy(() -> service.saveSubmissions(5L, 14L, put("\"NEW\"", null), 3L))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.PRECONDITION_FAILED);
                    assertThat(e.getCode()).isEqualTo("SUBMISSIONS_CHANGED");
                });
        verify(submissionRepository, never()).save(any());
    }

    @Test void withoutIfMatchTheCurrentRevisionIsLockedAndUsed() throws Exception {
        own("\"ABC-1234\"", "APPROVED");
        when(assignmentRepository.lockSubmissionRevision(14L)).thenReturn(4L);
        var state = service.saveSubmissions(5L, 14L, put("\"NEW\"", null), null);
        verify(assignmentRepository).bumpSubmissionRevision(14L, 4L);
        assertThat(state.revision()).isEqualTo(5L);
    }

    @Test void firstSaveUniquenessConflictBecomes409() throws Exception {
        when(submissionRepository.findByAssignmentIdAndFieldId(14L, 25L)).thenReturn(Optional.empty());
        doThrow(new org.springframework.dao.DataIntegrityViolationException("duplicate"))
                .when(submissionRepository).flush();
        assertThatThrownBy(() -> service.saveSubmissions(5L, 14L, put("\"NEW\"", null), null))
                .isInstanceOfSatisfying(com.jobhub.exception.ConflictException.class,
                        e -> assertThat(e.getCode()).isEqualTo("SUBMISSIONS_CONFLICT"));
    }

    @Test void valueEqualToTheReusedAnswerKeepsUsingItUnlessOverridden() throws Exception {
        plate.setReuseScope("PROVIDER");
        when(submissionRepository.findByAssignmentIdAndFieldId(14L, 25L)).thenReturn(Optional.empty());
        var source = new ProviderCustomFieldSubmission();
        source.setAssignmentId(99L); source.setFieldId(26L); source.setValueJson("\"ABC-1234\"");
        source.setReusableFieldType("TEXT"); source.setVerificationStatus("APPROVED");
        when(submissionRepository.findAllByProviderIdAndReusableCodeAndVerificationStatusOrderByUpdatedAtDesc(
                15L, "PLATE", "APPROVED")).thenReturn(List.of(source));
        service.saveSubmissions(5L, 14L, put("\"ABC-1234\"", null), null);
        assertNothingWritten();
        service.saveSubmissions(5L, 14L, put("\"ABC-1234\"", "OVERRIDE"), null);
        verify(submissionRepository).save(argThat(s -> s.getAssignmentId().equals(14L) && "PENDING".equals(s.getVerificationStatus())));
        assertThat(source.getValueJson()).isEqualTo("\"ABC-1234\"");
        assertThat(source.getAssignmentId()).isEqualTo(99L);
    }

    @Test void clearRemovesOnlyThisRegistrationsOwnRow() throws Exception {
        var row = own("\"ABC-1234\"", "APPROVED");
        service.saveSubmissions(5L, 14L, put(null, "CLEAR"), null);
        verify(submissionRepository).deleteAll(List.of(row));
        verify(approvalService).refreshProviderApprovals(15L);
    }

    @Test void clearWithoutAnOwnRowIsANoOp() throws Exception {
        when(submissionRepository.findByAssignmentIdAndFieldId(14L, 25L)).thenReturn(Optional.empty());
        service.saveSubmissions(5L, 14L, put(null, "CLEAR"), null);
        assertNothingWritten();
    }

    @Test void clearRejectsAValueAndProfileFields() throws Exception {
        assertThatThrownBy(() -> service.saveSubmissions(5L, 14L, put("\"x\"", "CLEAR"), null))
                .hasMessageContaining("must not include a value");
        plate.setValueSource("PROVIDER_PROFILE");
        assertThatThrownBy(() -> service.saveSubmissions(5L, 14L, put(null, "CLEAR"), null))
                .hasMessageContaining("provider profile");
    }

    @Test void clearCanRemoveARetiredFieldsLeftoverRow() throws Exception {
        plate.setStatus("INACTIVE");
        var row = own("\"ABC-1234\"", "APPROVED");
        service.saveSubmissions(5L, 14L, put(null, "CLEAR"), null);
        verify(submissionRepository).deleteAll(List.of(row));
        assertThatThrownBy(() -> service.saveSubmissions(5L, 14L, put("\"NEW\"", null), null))
                .hasMessageContaining("not available");
    }

    @Test void unknownActionAndMissingValueAreRejected() throws Exception {
        assertThatThrownBy(() -> service.saveSubmissions(5L, 14L, put("\"x\"", "DELETE"), null))
                .hasMessageContaining("Action must be");
        when(submissionRepository.findByAssignmentIdAndFieldId(14L, 25L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.saveSubmissions(5L, 14L, put(null, null), null))
                .hasMessageContaining("cannot be null");
    }

    @Test void requiredTextMustNotBeBlank() throws Exception {
        when(submissionRepository.findByAssignmentIdAndFieldId(14L, 25L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.saveSubmissions(5L, 14L, put("\"   \"", null), null))
                .hasMessageContaining("is required");
        plate.setRequired(false);
        service.saveSubmissions(5L, 14L, put("\"\"", null), null);
        verify(submissionRepository).save(argThat(s -> "\"\"".equals(s.getValueJson())));
    }

    @Test void historicalBlankRequiredAnswerCanBeResentUnchanged() throws Exception {
        var row = own("\"\"", "APPROVED");
        service.saveSubmissions(5L, 14L, put("\"\"", null), 2L);
        assertNothingWritten();
        assertThat(row.getVerificationStatus()).isEqualTo("APPROVED");
        assertThatThrownBy(() -> service.saveSubmissions(5L, 14L, put("\"  \"", null), null))
                .hasMessageContaining("is required");
    }

    @Test void requiredMultiSelectNeedsOneUniqueSelection() throws Exception {
        plate.setFieldType("MULTI_SELECT"); plate.setOptionsJson("[\"EN\",\"SI\"]");
        when(submissionRepository.findByAssignmentIdAndFieldId(14L, 25L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.saveSubmissions(5L, 14L, put("[]", null), null))
                .hasMessageContaining("at least one selection");
        assertThatThrownBy(() -> service.saveSubmissions(5L, 14L, put("[\"EN\",\"EN\"]", null), null))
                .hasMessageContaining("duplicate");
        plate.setRequired(false);
        service.saveSubmissions(5L, 14L, put("[]", null), null);
        verify(submissionRepository).save(argThat(s -> "[]".equals(s.getValueJson())));
    }

    @Test void falseAndZeroAreValidRequiredAnswers() throws Exception {
        when(submissionRepository.findByAssignmentIdAndFieldId(14L, 25L)).thenReturn(Optional.empty());
        plate.setFieldType("BOOLEAN");
        service.saveSubmissions(5L, 14L, put("false", null), null);
        plate.setFieldType("NUMBER");
        service.saveSubmissions(5L, 14L, put("0", null), null);
        verify(submissionRepository, times(2)).save(any());
    }

    @Test void adminRestrictedRegistrationCannotBeChanged() throws Exception {
        assignment.setAdminStatus("INACTIVE"); assignment.setStatus("INACTIVE");
        assertThatThrownBy(() -> service.saveSubmissions(5L, 14L, put("\"NEW\"", null), null))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(e.getCode()).isEqualTo("REGISTRATION_RESTRICTED");
                });
        verify(submissionRepository, never()).save(any());
    }

    @Test void providerPausedRegistrationStaysEditableAndPaused() throws Exception {
        assignment.setProviderStatus("INACTIVE"); assignment.setStatus("INACTIVE");
        own("\"ABC-1234\"", "APPROVED");
        service.saveSubmissions(5L, 14L, put("\"NEW\"", null), null);
        assertThat(assignment.getProviderStatus()).isEqualTo("INACTIVE");
        assertThat(assignment.getStatus()).isEqualTo("INACTIVE");
    }

    @Test void sharedFieldIsBlockedWhenAnyAffectedOptionIsSuspended() throws Exception {
        plate.setOptionIds(Set.of(12L, 13L));
        var healthy = new ProviderServiceOption(); healthy.setOptionId(12L); healthy.setAdminStatus("APPROVED");
        var suspended = new ProviderServiceOption(); suspended.setOptionId(13L); suspended.setAdminStatus("SUSPENDED");
        when(providerOptionRepository.findAllByAssignmentId(14L)).thenReturn(List.of(healthy, suspended));
        for (long id : new long[]{12L, 13L}) {
            var option = new ServiceOption(); option.setOptionId(id); option.setServiceProviderTypeId(1L);
            lenient().when(optionRepository.findByOptionIdAndServiceProviderTypeId(id, 1L)).thenReturn(Optional.of(option));
        }
        assertThatThrownBy(() -> service.saveSubmissions(5L, 14L, put("\"NEW\"", null), null))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("OPTION_RESTRICTED"));
        // A common field of the registration is not blocked by one suspended option.
        plate.setOptionIds(new java.util.LinkedHashSet<>());
        when(submissionRepository.findByAssignmentIdAndFieldId(14L, 25L)).thenReturn(Optional.empty());
        service.saveSubmissions(5L, 14L, put("\"NEW\"", null), null);
        verify(submissionRepository).save(any());
    }
}
