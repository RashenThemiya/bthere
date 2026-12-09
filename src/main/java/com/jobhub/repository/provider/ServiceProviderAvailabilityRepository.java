package com.jobhub.repository.provider;

import com.jobhub.entity.provider.ServiceProviderAvailability;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;

public interface ServiceProviderAvailabilityRepository
        extends JpaRepository<ServiceProviderAvailability, Long> {

    List<ServiceProviderAvailability> findAllByAssignmentIdAndScheduleTypeOrderByDayOfWeekAscStartTimeAsc(
            Long assignmentId, String scheduleType);

    List<ServiceProviderAvailability> findAllByAssignmentIdAndScheduleTypeOrderByAvailableDateAsc(
            Long assignmentId, String scheduleType);

    boolean existsByAssignmentIdAndScheduleTypeAndAvailableDate(
            Long assignmentId, String scheduleType, LocalDate availableDate);

    void deleteAllByAssignmentIdAndScheduleType(Long assignmentId, String scheduleType);
    /** Assignments that have at least one row of the given schedule type (completion summary bulk read). */
    @org.springframework.data.jpa.repository.Query("select distinct a.assignmentId from ServiceProviderAvailability a where a.assignmentId in :ids and a.scheduleType = :type")
    java.util.List<Long> findAssignmentIdsWithSchedule(@org.springframework.data.repository.query.Param("ids") java.util.Collection<Long> assignmentIds, @org.springframework.data.repository.query.Param("type") String scheduleType);
}
