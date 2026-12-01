package com.jobhub.repository.finance;

import com.jobhub.entity.finance.BankAccountDetail;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface BankAccountDetailRepository extends JpaRepository<BankAccountDetail, Long> {
    List<BankAccountDetail> findAllByMethodIdIn(Collection<Long> methodIds);
    List<BankAccountDetail> findAllByAccountNumberFingerprint(String fingerprint);

    /** Same bank account held by another user in an active (pending or verified) registration. */
    @Query("""
            select case when count(d) > 0 then true else false end
            from BankAccountDetail d, PaymentInstrument m
            where m.methodId = d.methodId and d.accountNumberFingerprint = :fingerprint
              and m.userId <> :userId and m.status in :statuses
            """)
    boolean existsForOtherUser(@Param("fingerprint") String fingerprint, @Param("userId") Long userId,
                               @Param("statuses") Collection<String> statuses);

    /** Admin review queue, oldest submission first. */
    @Query(value = """
            select d from BankAccountDetail d, PaymentInstrument m
            where m.methodId = d.methodId and m.status = :status
            order by d.submittedAt asc, d.methodId asc
            """, countQuery = """
            select count(d) from BankAccountDetail d, PaymentInstrument m
            where m.methodId = d.methodId and m.status = :status
            """)
    Page<BankAccountDetail> findAllByInstrumentStatus(@Param("status") String status, Pageable pageable);
}
