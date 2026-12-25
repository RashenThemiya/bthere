package com.jobhub.repository.customer;

import com.jobhub.entity.customer.CustomerDocumentUpload;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.time.Instant;
import java.util.*;

public interface CustomerDocumentUploadRepository extends JpaRepository<CustomerDocumentUpload, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from CustomerDocumentUpload u where u.objectKey = :key")
    Optional<CustomerDocumentUpload> lockByObjectKey(@Param("key") String key);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from CustomerDocumentUpload u where u.uploadId = :id")
    Optional<CustomerDocumentUpload> lockById(@Param("id") Long id);

    @Query("select u.uploadId from CustomerDocumentUpload u where u.status = 'UPLOADED' and u.createdAt < :before order by u.uploadId")
    List<Long> findAbandonedIds(@Param("before") Instant before, Pageable page);
}
