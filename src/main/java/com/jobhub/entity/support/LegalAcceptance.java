package com.jobhub.entity.support;

import com.jobhub.entity.CreatedEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Evidence that a user accepted one published Privacy Policy / Terms version. Append-only: a new version needs a new
 * row, and the copied type/version keep the record readable even if the document row is later archived.
 */
@Entity
@Table(name = "legal_acceptance",
        uniqueConstraints = @UniqueConstraint(name = "uk_legal_acceptance_user_document", columnNames = {"user_id", "document_id"}),
        indexes = @Index(name = "idx_legal_acceptance_user", columnList = "user_id"))
@Getter
@Setter
@NoArgsConstructor
public class LegalAcceptance extends CreatedEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long acceptanceId;
    @Column(name = "user_id", nullable = false)
    private Long userId;
    @Column(name = "document_id", nullable = false)
    private Long documentId;
    @Column(nullable = false, length = 30)
    private String type;
    @Column(nullable = false, length = 30)
    private String version;
    /** The app the user accepted from: CUSTOMER or SERVICE_PROVIDER. */
    @Column(nullable = false, length = 20)
    private String audience;
    @Column(length = 45)
    private String ipAddress;
    @Column(length = 255)
    private String userAgent;
}
