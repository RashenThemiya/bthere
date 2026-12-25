package com.jobhub.repository.customer;

import com.jobhub.entity.customer.Customer;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface CustomerRepository extends JpaRepository<Customer, Long> {

    Optional<Customer> findByUserId(Long userId);

    /** Serializes one customer's requirement submissions (duplicate retries, two devices). */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select c from Customer c where c.customerId = :id")
    Optional<Customer> lockById(@org.springframework.data.repository.query.Param("id") Long id);
}
