package com.jobhub.repository.finance;

import com.jobhub.entity.finance.WalletWithdrawal;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface WalletWithdrawalRepository extends JpaRepository<WalletWithdrawal, Long> {
    Page<WalletWithdrawal> findAllByStatusOrderByIntentIdAsc(String status, Pageable pageable);
    Page<WalletWithdrawal> findAllByStatusOrderByIntentIdDesc(String status, Pageable pageable);
    Page<WalletWithdrawal> findAllByUserIdOrderByIntentIdDesc(Long userId, Pageable pageable);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select w from WalletWithdrawal w where w.intentId = :id")
    Optional<WalletWithdrawal> lockById(@Param("id") Long id);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select w from WalletWithdrawal w where w.intentId in :ids order by w.intentId")
    List<WalletWithdrawal> lockAllById(@Param("ids") Collection<Long> ids);
    List<WalletWithdrawal> findAllByPaymasterFileIdOrderByIntentIdAsc(Long fileId);
    List<WalletWithdrawal> findAllByPaymasterFileIdIn(Collection<Long> fileIds);
}
