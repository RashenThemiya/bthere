-- Durable deletion queue: deleting an object must remain retryable after database or storage failures.
CREATE TABLE provider_evidence_gc (
 object_key VARCHAR(512) PRIMARY KEY, user_id BIGINT NOT NULL,
 state VARCHAR(20) NOT NULL, created_at TIMESTAMP(6) NOT NULL,
 completed_at TIMESTAMP(6), INDEX ix_evidence_gc_state(state,created_at)
);
