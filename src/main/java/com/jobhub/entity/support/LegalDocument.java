package com.jobhub.entity.support;

import com.jobhub.entity.AuditedEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * One version of a Privacy Policy or Terms document. DRAFT is editable; PUBLISHED is immutable and becomes current
 * on {@code effectiveDate}; ARCHIVED is withdrawn. marketId null = every market; audience ALL/CUSTOMER/SERVICE_PROVIDER.
 */
@Entity
@Table(name = "legal_document", indexes = @Index(name = "idx_legal_document_lookup", columnList = "type, status, language"))
@Getter
@Setter
@NoArgsConstructor
public class LegalDocument extends AuditedEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long documentId;
    @Version
    private Long rowVersion;
    /** PRIVACY_POLICY or TERMS_OF_SERVICE. */
    @Column(nullable = false, length = 30)
    private String type;
    @Column(nullable = false, length = 20)
    private String audience;
    private Long marketId;
    @Column(nullable = false, length = 8)
    private String language;
    @Column(nullable = false, length = 30)
    private String version;
    @Column(nullable = false, length = 200)
    private String title;
    @Column(length = 500)
    private String url;
    @Column(columnDefinition = "LONGTEXT")
    private String content;
    @Column(nullable = false)
    private LocalDate effectiveDate;
    @Column(nullable = false, length = 20)
    private String status;
    private LocalDateTime publishedAt;
}
