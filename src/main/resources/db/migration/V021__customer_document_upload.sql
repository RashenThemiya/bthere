-- Tracks private customer uploads so unsubmitted files can be found and, only when enabled, cleaned up.
-- Additive: existing files have no row and are never selected by cleanup.
CREATE TABLE customer_document_upload (
 upload_id BIGINT NOT NULL AUTO_INCREMENT,
 user_id BIGINT NOT NULL,
 object_key VARCHAR(255) NOT NULL,
 content_type VARCHAR(50) NOT NULL,
 size_bytes BIGINT NOT NULL,
 status VARCHAR(20) NOT NULL,
 created_at DATETIME(6) NOT NULL,
 submitted_at DATETIME(6) NULL,
 deleted_at DATETIME(6) NULL,
 PRIMARY KEY (upload_id),
 CONSTRAINT uk_customer_upload_key UNIQUE (object_key),
 INDEX idx_customer_upload_status_created (status, created_at)
);
