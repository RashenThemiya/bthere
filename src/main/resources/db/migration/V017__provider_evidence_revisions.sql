-- Effective legacy rows remain in place. Revisions do not enter customer read paths until promotion.
CREATE TABLE provider_evidence_head (
 target_key VARCHAR(100) PRIMARY KEY, provider_id BIGINT NOT NULL,
 effective_revision_id VARCHAR(36), effective_hash VARCHAR(64), version BIGINT NOT NULL DEFAULT 0
);
CREATE TABLE provider_evidence_revision (
 revision_id VARCHAR(36) PRIMARY KEY, user_id BIGINT NOT NULL, provider_id BIGINT NOT NULL,
 kind VARCHAR(20) NOT NULL, target_id BIGINT NOT NULL, operation VARCHAR(20) NOT NULL,
 prior_revision_id VARCHAR(36), base_revision_id VARCHAR(36), idempotency_key VARCHAR(100) NOT NULL,
 payload_hash VARCHAR(64) NOT NULL, base_hash VARCHAR(64) NOT NULL, schema_hash VARCHAR(64) NOT NULL,
 payload_json LONGTEXT NOT NULL, before_json LONGTEXT NOT NULL, submitted_at TIMESTAMP(6) NOT NULL,
 state VARCHAR(20) NOT NULL, retained_state VARCHAR(20), reviewed_by BIGINT, reviewed_at TIMESTAMP(6), review_note VARCHAR(1000),
 UNIQUE KEY uk_evidence_retry (user_id,idempotency_key),
 INDEX ix_evidence_target (kind,target_id,state), INDEX ix_evidence_review (state,submitted_at)
);
CREATE TABLE provider_evidence_upload (
 upload_id VARCHAR(36) PRIMARY KEY, user_id BIGINT NOT NULL, client_file_id VARCHAR(100) NOT NULL,
 object_key VARCHAR(512) NOT NULL, content_type VARCHAR(100) NOT NULL, byte_size BIGINT NOT NULL,
 content_hash VARCHAR(64) NOT NULL, state VARCHAR(20) NOT NULL,
 expires_at TIMESTAMP(6) NOT NULL, created_at TIMESTAMP(6) NOT NULL,
 UNIQUE KEY uk_evidence_upload_retry(user_id,client_file_id), UNIQUE KEY uk_evidence_upload_object(object_key),
 INDEX ix_evidence_upload_expiry(state,expires_at)
);
