package com.jobhub.repository.finance;

import com.jobhub.entity.finance.PaymasterExportFile;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface PaymasterExportFileRepository extends JpaRepository<PaymasterExportFile, Long> {
    List<PaymasterExportFile> findAllByExportIdInOrderByExportIdDescFileSequenceAsc(Collection<Long> exportIds);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select f from PaymasterExportFile f where f.fileId = :id")
    Optional<PaymasterExportFile> lockById(@Param("id") Long id);
}
