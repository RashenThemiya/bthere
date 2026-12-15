package com.jobhub.entity.provider;
import jakarta.persistence.*;
import lombok.*;

@Entity @Getter @Setter @NoArgsConstructor @Table(name="provider_evidence_head")
public class ProviderEvidenceHead {
    @Id @Column(length=100) private String targetKey;
    @Column(nullable=false) private Long providerId;
    @Column(length=36) private String effectiveRevisionId;
    @Column(length=64) private String effectiveHash;
    @Version private long version;
}
