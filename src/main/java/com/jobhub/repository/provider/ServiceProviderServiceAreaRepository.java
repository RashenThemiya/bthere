package com.jobhub.repository.provider;

import com.jobhub.entity.provider.ServiceProviderServiceArea;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ServiceProviderServiceAreaRepository
        extends JpaRepository<ServiceProviderServiceArea, Long> {

    List<ServiceProviderServiceArea> findAllByAssignmentIdOrderByLocationNameAsc(Long assignmentId);

    List<ServiceProviderServiceArea> findAllByAssignmentIdAndOptionIdAndDeliveryModeOrderByLocationNameAsc(
            Long assignmentId, Long optionId, String deliveryMode);

    boolean existsByAssignmentIdAndOptionIdAndDeliveryMode(
            Long assignmentId, Long optionId, String deliveryMode);

    void deleteAllByAssignmentId(Long assignmentId);

    void deleteAllByAssignmentIdAndOptionIdAndDeliveryMode(
            Long assignmentId, Long optionId, String deliveryMode);
    /** Distinct (assignmentId, optionId, deliveryMode) that have at least one area (completion summary bulk read). */
    @org.springframework.data.jpa.repository.Query("select distinct a.assignmentId, a.optionId, a.deliveryMode from ServiceProviderServiceArea a where a.assignmentId in :ids")
    java.util.List<Object[]> findAreaKeys(@org.springframework.data.repository.query.Param("ids") java.util.Collection<Long> assignmentIds);
}
