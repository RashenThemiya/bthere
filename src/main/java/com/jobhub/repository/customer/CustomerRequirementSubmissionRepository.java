package com.jobhub.repository.customer;
import com.jobhub.entity.customer.CustomerRequirementSubmission;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.domain.*;
import java.util.*;
public interface CustomerRequirementSubmissionRepository extends JpaRepository<CustomerRequirementSubmission, Long> {
    List<CustomerRequirementSubmission> findAllByCustomerId(Long customerId);
    List<CustomerRequirementSubmission> findAllByRequirementId(Long requirementId);
    Optional<CustomerRequirementSubmission> findByCustomerIdAndRequirementId(Long customerId, Long requirementId);
    Page<CustomerRequirementSubmission> findAllByStatus(String status, Pageable pageable);
    /** Expiry notices: answers in the given states whose expiry date falls in [from, to]. */
    List<CustomerRequirementSubmission> findAllByExpiresOnBetweenAndStatusIn(java.time.LocalDate from, java.time.LocalDate to,
                                                                            Collection<String> statuses);
    /** Cleanup safety: is this private key still named in any customer answer? */
    boolean existsByValueJsonContaining(String fragment);
}
