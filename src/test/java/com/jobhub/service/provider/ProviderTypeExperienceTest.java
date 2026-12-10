package com.jobhub.service.provider;

import com.jobhub.dto.provider.ProviderTypeAssignmentRequest;
import com.jobhub.entity.provider.ServiceProvider;
import com.jobhub.entity.provider.ServiceProviderType;
import com.jobhub.entity.provider.ServiceProviderTypeAssignment;
import com.jobhub.repository.provider.*;
import com.jobhub.service.audit.AuditService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProviderTypeExperienceTest {
    @Mock ProviderProfileService profiles;
    @Mock ServiceProviderTypeRepository types;
    @Mock ServiceProviderTypeAssignmentRepository assignments;
    @Mock ServiceTypeDocumentRequirementRepository requirements;
    @Mock DocumentTypeRepository documents;
    @Mock ProviderServiceApprovalService approvals;
    @Mock AuditService audit;
    @InjectMocks ProviderTypeService service;

    @Test void omittedExperienceDoesNotEraseAnExistingValue() {
        var provider = new ServiceProvider(); provider.setServiceProviderId(4L);
        var type = new ServiceProviderType(); type.setServiceProviderTypeId(3L); type.setStatus("ACTIVE");
        var assignment = new ServiceProviderTypeAssignment(); assignment.setAssignmentId(14L);
        assignment.setServiceProviderId(4L); assignment.setServiceProviderTypeId(3L);
        assignment.setExperienceYears(BigDecimal.valueOf(5));
        when(profiles.findByUserId(8L)).thenReturn(provider);
        when(types.findById(3L)).thenReturn(Optional.of(type));
        when(assignments.findByServiceProviderIdAndServiceProviderTypeId(4L, 3L)).thenReturn(Optional.of(assignment));
        when(assignments.save(any())).thenAnswer(i -> i.getArgument(0));
        when(approvals.requiredDocumentTypeIds(any(ServiceProviderTypeAssignment.class))).thenReturn(Set.of());
        when(approvals.satisfiedDocumentTypeIds(anyLong(), any(ServiceProviderTypeAssignment.class))).thenReturn(Set.of());
        service.addAssignment(8L, new ProviderTypeAssignmentRequest(3L, null));
        assertThat(assignment.getExperienceYears()).isEqualByComparingTo("5");
    }

    private ServiceProviderTypeAssignment paused() {
        var assignment = new ServiceProviderTypeAssignment(); assignment.setAssignmentId(14L);
        assignment.setServiceProviderId(4L); assignment.setServiceProviderTypeId(3L);
        assignment.setProviderStatus("INACTIVE"); assignment.setAdminStatus("ACTIVE"); assignment.setStatus("INACTIVE");
        assignment.setVerificationStatus("APPROVED"); assignment.setExperienceYears(BigDecimal.valueOf(5));
        return assignment;
    }

    private void common(ServiceProviderTypeAssignment assignment) {
        var provider = new ServiceProvider(); provider.setServiceProviderId(4L);
        var type = new ServiceProviderType(); type.setServiceProviderTypeId(3L); type.setStatus("ACTIVE");
        when(profiles.findByUserId(8L)).thenReturn(provider);
        lenient().when(types.findById(3L)).thenReturn(Optional.of(type));
        lenient().when(assignments.save(any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(approvals.satisfiedDocumentTypeIds(anyLong(), any(ServiceProviderTypeAssignment.class))).thenReturn(Set.of());
        lenient().when(approvals.requiredDocumentTypeIds(any(ServiceProviderTypeAssignment.class))).thenReturn(Set.of());
    }

    @Test void patchChangesOnlyExperienceAndKeepsActivity() {
        var assignment = paused(); common(assignment);
        when(assignments.findByAssignmentIdAndServiceProviderId(14L, 4L)).thenReturn(Optional.of(assignment));
        service.updateExperience(8L, 14L, BigDecimal.valueOf(7));
        assertThat(assignment.getExperienceYears()).isEqualByComparingTo("7");
        assertThat(assignment.getProviderStatus()).isEqualTo("INACTIVE");
        assertThat(assignment.getStatus()).isEqualTo("INACTIVE");
        assertThat(assignment.getVerificationStatus()).isEqualTo("APPROVED");
        verify(approvals, never()).refreshProviderApprovals(any());
    }

    @Test void patchIsRefusedOnARestrictedRegistrationUnlessUnchanged() {
        var assignment = paused(); assignment.setAdminStatus("INACTIVE"); common(assignment);
        when(assignments.findByAssignmentIdAndServiceProviderId(14L, 4L)).thenReturn(Optional.of(assignment));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.updateExperience(8L, 14L, BigDecimal.valueOf(7)))
                .isInstanceOf(com.jobhub.exception.ApiException.class);
        service.updateExperience(8L, 14L, BigDecimal.valueOf(5));
        assertThat(assignment.getExperienceYears()).isEqualByComparingTo("5");
    }

    @Test void repostingAnExistingRegistrationNoLongerReactivatesIt() {
        var assignment = paused(); common(assignment);
        when(assignments.findByServiceProviderIdAndServiceProviderTypeId(4L, 3L)).thenReturn(Optional.of(assignment));
        service.addAssignment(8L, new ProviderTypeAssignmentRequest(3L, BigDecimal.valueOf(6)));
        assertThat(assignment.getProviderStatus()).isEqualTo("INACTIVE");
        assertThat(assignment.getStatus()).isEqualTo("INACTIVE");
        assertThat(assignment.getExperienceYears()).isEqualByComparingTo("6");
    }
}
