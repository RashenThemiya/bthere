package com.jobhub.entity.finance;

import com.jobhub.entity.CreatedEntity;
import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * One bank upload file, stored in private storage with its SHA-256. Status: GENERATED, PAYMENT_PROCESSING (downloaded
 * for upload to the bank; its withdrawals can now be marked paid) or CANCELLED (only from GENERATED).
 */
@Entity @Getter @Setter @NoArgsConstructor
@Table(name = "paymaster_export_file")
public class PaymasterExportFile extends CreatedEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long fileId;
    @Column(nullable = false) private Long exportId;
    @Column(nullable = false) private Integer fileSequence;
    @Column(nullable = false, length = 120) private String fileName;
    @Column(nullable = false, length = 24) private String status;
    @Column(nullable = false, precision = 19, scale = 2) private BigDecimal fileAmount;
    @Column(nullable = false) private Integer withdrawalCount;
    @Column(nullable = false, length = 300) private String storageKey;
    @Column(nullable = false, length = 64, columnDefinition = "char(64)") private String sha256;
    @Column(nullable = false) private Long sizeBytes;
    @Column(nullable = false) private Integer downloadCount;
    private Long lastDownloadedByUserId;
    private Instant lastDownloadedAt;
    private Long processingByUserId;
    private Instant processingAt;
    private Long cancelledByUserId;
    private Instant cancelledAt;
}
