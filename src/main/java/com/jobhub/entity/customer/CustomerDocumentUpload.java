package com.jobhub.entity.customer;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

/**
 * One private customer upload (POST /uploads/documents). UPLOADED until an answer names it (SUBMITTED); an
 * unsubmitted upload past the retention period may be removed by the cleanup worker (DELETED). Uploads made before
 * this table existed have no row and are never touched by cleanup.
 */
@Entity
@Table(name = "customer_document_upload",
        uniqueConstraints = @UniqueConstraint(name = "uk_customer_upload_key", columnNames = "object_key"),
        indexes = @Index(name = "idx_customer_upload_status_created", columnList = "status,created_at"))
@Getter @Setter @NoArgsConstructor
public class CustomerDocumentUpload {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long uploadId;
    @Column(nullable = false) private Long userId;
    @Column(name = "object_key", nullable = false, length = 255) private String objectKey;
    @Column(nullable = false, length = 50) private String contentType;
    @Column(nullable = false) private long sizeBytes;
    @Column(nullable = false, length = 20) private String status;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    private Instant submittedAt;
    private Instant deletedAt;
}
