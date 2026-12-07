package com.jobhub.entity.provider;

import com.jobhub.entity.AuditedEntity;
import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(name = "document_type", uniqueConstraints = @UniqueConstraint(name = "uk_document_type_code", columnNames = "code"))
@Getter
@Setter
@NoArgsConstructor
public class DocumentType extends AuditedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long documentTypeId;
    private String name;
    private String description;
    /**
     * Legacy database column retained for compatibility. Document requirement
     * rules are configured per service in ServiceTypeDocumentRequirement.
     */
    @Deprecated
    private boolean isRequired;
    private boolean hasExpiry;
    private String status;
    private String issuedDateMode;
    private String expiryDateMode;
    @Column(columnDefinition = "LONGTEXT")
    private String partsJson;
    /** Stable identifier, the same on every server (IDs are not). Null for types not yet given one. */
    @Column(length = 50)
    private String code;
    /** Presentation-only camera/crop guidance (DocumentCaptureConfig JSON); never used for eligibility. */
    @Column(columnDefinition = "TEXT")
    private String captureConfigJson;

    public java.util.List<com.jobhub.dto.provider.DocumentPartDefinition> effectiveParts() {
        return DocumentParts.definitions(partsJson);
    }

    public com.jobhub.dto.provider.DocumentCaptureConfig effectiveCaptureConfig() {
        return DocumentParts.captureConfig(captureConfigJson);
    }

    public String effectiveIssuedDateMode() {
        return issuedDateMode == null ? "OPTIONAL" : issuedDateMode;
    }

    public String effectiveExpiryDateMode() {
        return expiryDateMode == null ? (hasExpiry ? "REQUIRED" : "OPTIONAL") : expiryDateMode;
    }
}

