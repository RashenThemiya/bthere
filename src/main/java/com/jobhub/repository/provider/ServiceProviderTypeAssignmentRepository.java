package com.jobhub.repository.provider;

import com.jobhub.entity.provider.ServiceProviderTypeAssignment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ServiceProviderTypeAssignmentRepository
        extends JpaRepository<ServiceProviderTypeAssignment, Long> {

    List<ServiceProviderTypeAssignment> findAllByServiceProviderIdAndStatus(
            Long serviceProviderId,
            String status
    );

    void deleteAllByServiceProviderId(Long serviceProviderId);

    List<ServiceProviderTypeAssignment> findAllByServiceProviderId(Long serviceProviderId);

    List<ServiceProviderTypeAssignment> findAllByServiceProviderTypeId(
            Long serviceProviderTypeId
    );

    Optional<ServiceProviderTypeAssignment> findByServiceProviderIdAndServiceProviderTypeId(
            Long serviceProviderId,
            Long serviceProviderTypeId
    );

    Optional<ServiceProviderTypeAssignment> findByAssignmentIdAndServiceProviderId(
            Long assignmentId,
            Long serviceProviderId
    );

    long countByVerificationStatus(String status);

    /** Compare-and-update of the submission revision; 0 rows means another write got there first. Locks the row. */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query(nativeQuery = true, value =
            "UPDATE service_provider_type_assignment SET submission_revision = submission_revision + 1 "
            + "WHERE assignment_id = :id AND submission_revision = :expected")
    int bumpSubmissionRevision(@org.springframework.data.repository.query.Param("id") Long id,
                               @org.springframework.data.repository.query.Param("expected") long expected);

    @org.springframework.data.jpa.repository.Query(nativeQuery = true, value =
            "SELECT submission_revision FROM service_provider_type_assignment WHERE assignment_id = :id FOR UPDATE")
    long lockSubmissionRevision(@org.springframework.data.repository.query.Param("id") Long id);
}
