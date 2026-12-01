package com.jobhub.repository.finance;

import com.jobhub.entity.finance.BankBranch;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface BankBranchRepository extends JpaRepository<BankBranch, Long> {
    List<BankBranch> findAllByBankIdOrderByNameAscCodeAsc(Long bankId);
    List<BankBranch> findAllByBankIdAndStatusOrderByNameAscCodeAsc(Long bankId, String status);

    /** Active branch count per bank, in one query for the whole bank list. Rows: [bankId, count]. */
    @Query("select b.bankId, count(b) from BankBranch b where b.bankId in :bankIds and b.status = 'ACTIVE' group by b.bankId")
    List<Object[]> countActiveByBank(@Param("bankIds") Collection<Long> bankIds);
}
