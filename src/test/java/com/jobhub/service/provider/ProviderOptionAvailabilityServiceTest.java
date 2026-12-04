package com.jobhub.service.provider;

import com.jobhub.dto.provider.*;
import com.jobhub.entity.provider.*;
import com.jobhub.repository.provider.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProviderOptionAvailabilityServiceTest {
    @Mock ProviderProfileService profiles;
    @Mock ServiceProviderTypeAssignmentRepository assignments;
    @Mock ProviderServiceOptionRepository options;
    @Mock ProviderOptionAvailabilityRepository rows;
    @Mock ProviderAvailabilityService legacy;
    @Mock ProviderServiceApprovalService approvals;
    @InjectMocks ProviderOptionAvailabilityService service;

    @Test void firstOptionScheduleCopiesParentDatesAndPreservesOtherOptions() {
        var provider = new ServiceProvider(); provider.setServiceProviderId(4L);
        var assignment = new ServiceProviderTypeAssignment(); assignment.setAssignmentId(14L);
        var option = new ProviderServiceOption(); option.setProviderId(4L); option.setProviderOptionId(55L);
        when(profiles.findByUserId(8L)).thenReturn(provider);
        when(assignments.findByAssignmentIdAndServiceProviderId(14L, 4L)).thenReturn(Optional.of(assignment));
        when(options.findByAssignmentIdAndOptionId(14L, 12L)).thenReturn(Optional.of(option));
        when(legacy.getUnavailableDates(8L, 14L)).thenReturn(List.of(new ProviderUnavailableDateResponse(7L, LocalDate.of(2030, 1, 12), "leave")));
        var request = new ProviderScheduleRequest(false, false, List.of(new ProviderScheduleRequest.WeeklySlot(DayOfWeek.MONDAY, LocalTime.of(9, 0), LocalTime.of(17, 0))));
        service.replaceSchedule(8L, 14L, 12L, request);
        assertThat(option.getScheduleAnyDay()).isFalse();
        verify(rows).save(argThat(r -> "UNAVAILABLE_DATE".equals(r.getScheduleType()) && r.getAvailableDate().equals(LocalDate.of(2030, 1, 12))));
        verify(rows).deleteAllByProviderOptionIdAndScheduleType(55L, "WEEKLY");
        verify(legacy, never()).replaceSchedule(anyLong(), anyLong(), any());
    }
}
