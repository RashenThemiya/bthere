package com.jobhub.repository.finance;

import com.jobhub.entity.finance.PaymasterExport;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PaymasterExportRepository extends JpaRepository<PaymasterExport, Long> {
    Page<PaymasterExport> findAllByOrderByExportIdDesc(Pageable pageable);
}
