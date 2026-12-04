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
}
