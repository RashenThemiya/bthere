package com.jobhub.service.provider;

import com.jobhub.dto.provider.*;
import com.jobhub.entity.provider.*;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.repository.provider.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDate;
import java.util.*;

@Service @RequiredArgsConstructor
public class ProviderOptionAvailabilityService {
    private final ProviderProfileService profiles;
    private final ServiceProviderTypeAssignmentRepository assignments;
    private final ProviderServiceOptionRepository options;
    private final ProviderOptionAvailabilityRepository rows;
    private final ProviderAvailabilityService legacy;
    private final ProviderServiceApprovalService approvals;

    private ProviderServiceOption selected(Long userId, Long assignmentId, Long optionId) {
        var provider = profiles.findByUserId(userId);
        assignments.findByAssignmentIdAndServiceProviderId(assignmentId, provider.getServiceProviderId())
                .orElseThrow(() -> new ResourceNotFoundException("Provider service not found"));
        return options.findByAssignmentIdAndOptionId(assignmentId, optionId)
                .orElseThrow(() -> new ResourceNotFoundException("Selected service option not found"));
    }

    /** Like selected, and refuses when the registration or this option is administratively restricted. */
    private ProviderServiceOption editable(Long userId, Long assignmentId, Long optionId) {
        var provider = profiles.findByUserId(userId);
        var assignment = assignments.findByAssignmentIdAndServiceProviderId(assignmentId, provider.getServiceProviderId())
                .orElseThrow(() -> new ResourceNotFoundException("Provider service not found"));
        var option = options.findByAssignmentIdAndOptionId(assignmentId, optionId)
                .orElseThrow(() -> new ResourceNotFoundException("Selected service option not found"));
        RegistrationEditGuard.requireOptionsEditable(assignment, List.of(option));
        return option;
    }

    @Transactional(readOnly = true)
    public ProviderScheduleResponse getSchedule(Long userId, Long assignmentId, Long optionId) {
        var option = selected(userId, assignmentId, optionId);
        if (option.getScheduleAnyDay() == null) return legacy.getSchedule(userId, assignmentId);
        return response(option);
    }

    @Transactional
    public ProviderScheduleResponse replaceSchedule(Long userId, Long assignmentId, Long optionId, ProviderScheduleRequest in) {
        var option = editable(userId, assignmentId, optionId);
        validate(in);
        // The legacy read also checks that availability is enabled for this service.
        legacy.getSchedule(userId, assignmentId);
        materializeDates(userId, assignmentId, option);
        rows.deleteAllByProviderOptionIdAndScheduleType(option.getProviderOptionId(), "WEEKLY");
        option.setScheduleAnyDay(in.availableAnyDay()); option.setScheduleAnyTime(in.availableAnyTime());
        options.save(option);
        for (var slot : in.weeklySlots()) {
            var row = new ProviderOptionAvailability(); row.setProviderOptionId(option.getProviderOptionId());
            row.setScheduleType("WEEKLY"); row.setDayOfWeek(slot.dayOfWeek());
            row.setStartTime(in.availableAnyTime() ? null : slot.startTime());
            row.setEndTime(in.availableAnyTime() ? null : slot.endTime()); rows.save(row);
        }
        approvals.refreshProviderApprovals(option.getProviderId());
        return response(option);
    }

    @Transactional(readOnly = true)
    public List<ProviderUnavailableDateResponse> dates(Long userId, Long assignmentId, Long optionId) {
        var option = selected(userId, assignmentId, optionId);
        if (option.getScheduleAnyDay() == null) return legacy.getUnavailableDates(userId, assignmentId);
        return rows.findAllByProviderOptionIdAndScheduleTypeOrderByIdAsc(option.getProviderOptionId(), "UNAVAILABLE_DATE")
                .stream().map(r -> new ProviderUnavailableDateResponse(r.getId(), r.getAvailableDate(), r.getReason())).toList();
    }

    @Transactional
    public ProviderUnavailableDateResponse addDate(Long userId, Long assignmentId, Long optionId, ProviderUnavailableDateRequest in) {
        var option = selected(userId, assignmentId, optionId);
        if (in.date().isBefore(LocalDate.now())) throw new IllegalArgumentException("Unavailable date cannot be in the past");
        materialize(userId, assignmentId, optionId, option);
        if (rows.existsByProviderOptionIdAndScheduleTypeAndAvailableDate(option.getProviderOptionId(), "UNAVAILABLE_DATE", in.date()))
            throw new IllegalArgumentException("This date is already marked unavailable");
        var row = new ProviderOptionAvailability(); row.setProviderOptionId(option.getProviderOptionId());
        row.setScheduleType("UNAVAILABLE_DATE"); row.setAvailableDate(in.date());
        row.setReason(in.reason() == null || in.reason().isBlank() ? null : in.reason().trim());
        row = rows.save(row); return new ProviderUnavailableDateResponse(row.getId(), row.getAvailableDate(), row.getReason());
    }

    @Transactional
    public void deleteDate(Long userId, Long assignmentId, Long optionId, Long dateId) {
        var option = selected(userId, assignmentId, optionId);
        if (option.getScheduleAnyDay() == null)
            throw new IllegalArgumentException("Save an option schedule first to edit inherited unavailable dates");
        var row = rows.findById(dateId).filter(r -> option.getProviderOptionId().equals(r.getProviderOptionId())
                && "UNAVAILABLE_DATE".equals(r.getScheduleType())).orElseThrow(() -> new ResourceNotFoundException("Unavailable date not found"));
        rows.delete(row);
    }

    private void materialize(Long userId, Long assignmentId, Long optionId, ProviderServiceOption option) {
        if (option.getScheduleAnyDay() != null) return;
        var old = legacy.getSchedule(userId, assignmentId);
        var slots = old.weeklySlots().stream().map(s -> new ProviderScheduleRequest.WeeklySlot(s.dayOfWeek(), s.startTime(), s.endTime())).toList();
        replaceSchedule(userId, assignmentId, optionId, new ProviderScheduleRequest(old.availableAnyDay(), old.availableAnyTime(), slots));
    }
    private void materializeDates(Long userId, Long assignmentId, ProviderServiceOption option) {
        if (option.getScheduleAnyDay() != null) return;
        for (var date : legacy.getUnavailableDates(userId, assignmentId)) {
            var row = new ProviderOptionAvailability(); row.setProviderOptionId(option.getProviderOptionId());
            row.setScheduleType("UNAVAILABLE_DATE"); row.setAvailableDate(date.date()); row.setReason(date.reason()); rows.save(row);
        }
    }
    private ProviderScheduleResponse response(ProviderServiceOption option) {
        var slots = rows.findAllByProviderOptionIdAndScheduleTypeOrderByIdAsc(option.getProviderOptionId(), "WEEKLY").stream()
                .map(r -> new ProviderScheduleResponse.WeeklySlot(r.getId(), r.getDayOfWeek(), r.getStartTime(), r.getEndTime())).toList();
        return new ProviderScheduleResponse(option.getScheduleAnyDay(), option.getScheduleAnyTime(), slots);
    }
    private void validate(ProviderScheduleRequest in) {
        if (in.availableAnyDay() && !in.availableAnyTime()) throw new IllegalArgumentException("Select daily time slots, or enable availableAnyTime with availableAnyDay");
        if (in.availableAnyDay() && !in.weeklySlots().isEmpty()) throw new IllegalArgumentException("Weekly slots must be empty when availableAnyDay is true");
        if (!in.availableAnyDay() && in.weeklySlots().isEmpty()) throw new IllegalArgumentException("Select at least one weekly slot or enable availableAnyDay");
        Set<String> seen = new HashSet<>();
        for (var slot : in.weeklySlots()) {
            if (!in.availableAnyTime() && (slot.startTime() == null || slot.endTime() == null || !slot.startTime().isBefore(slot.endTime())))
                throw new IllegalArgumentException("Every weekly slot requires a start time before its end time");
            if (!seen.add(slot.dayOfWeek() + ":" + (in.availableAnyTime() ? "all" : slot.startTime() + ":" + slot.endTime())))
                throw new IllegalArgumentException("Weekly availability contains duplicate slots");
        }
    }
}
