package com.jobhub.entity.provider;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

/** Content is append-only. Only the decision metadata can change after submission. */
@Entity @Getter @Setter @NoArgsConstructor
@Table(name="provider_evidence_revision",uniqueConstraints=@UniqueConstraint(name="uk_evidence_retry",columnNames={"user_id","idempotency_key"}))
public class ProviderEvidenceRevision {
    @Id @Column(length=36) private String revisionId;
    @Column(nullable=false,updatable=false) private Long userId;
    @Column(nullable=false,updatable=false) private Long providerId;
    @Column(nullable=false,length=20,updatable=false) private String kind;
    @Column(nullable=false,updatable=false) private Long targetId;
    @Column(nullable=false,length=20,updatable=false) private String operation;
    @Column(length=36,updatable=false) private String priorRevisionId;
    @Column(length=36,updatable=false) private String baseRevisionId;
    @Column(nullable=false,length=100,updatable=false) private String idempotencyKey;
    @Column(nullable=false,length=64,updatable=false) private String payloadHash;
    @Column(nullable=false,length=64,updatable=false) private String baseHash;
    @Column(nullable=false,length=64,updatable=false) private String schemaHash;
    @Column(columnDefinition="LONGTEXT",nullable=false,updatable=false) private String payloadJson;
    @Column(columnDefinition="LONGTEXT",nullable=false,updatable=false) private String beforeJson;
    @Column(nullable=false,updatable=false) private Instant submittedAt;
    @Column(nullable=false,length=20) private String state;
    @Column(length=20) private String retainedState;
    private Long reviewedBy;
    private Instant reviewedAt;
    @Column(length=1000) private String reviewNote;
}
