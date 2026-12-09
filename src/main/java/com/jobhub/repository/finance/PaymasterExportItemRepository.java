package com.jobhub.repository.finance;

import com.jobhub.entity.finance.PaymasterExportItem;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface PaymasterExportItemRepository extends JpaRepository<PaymasterExportItem, Long> {
    List<PaymasterExportItem> findAllByFileIdOrderByLineNumberAsc(Long fileId);
}
