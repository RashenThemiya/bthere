package com.jobhub.repository.finance;

import com.jobhub.entity.finance.GenieCustomer;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface GenieCustomerRepository extends JpaRepository<GenieCustomer, Long> {
    Optional<GenieCustomer> findByUserIdAndMode(Long userId, String mode);
}
