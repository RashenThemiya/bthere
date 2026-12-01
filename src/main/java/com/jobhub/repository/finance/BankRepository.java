package com.jobhub.repository.finance;

import com.jobhub.entity.finance.Bank;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface BankRepository extends JpaRepository<Bank, Long> {
    List<Bank> findAllByCountryCodeOrderByDisplayOrderAscNameAsc(String countryCode);
    List<Bank> findAllByOrderByCountryCodeAscDisplayOrderAscNameAsc();
    List<Bank> findAllByCountryCodeAndStatusOrderByDisplayOrderAscNameAsc(String countryCode, String status);
    Optional<Bank> findByCountryCodeAndCode(String countryCode, String code);
    long countByCountryCode(String countryCode);
}
