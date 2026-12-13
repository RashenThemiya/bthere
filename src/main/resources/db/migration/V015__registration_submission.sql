-- No legacy status rewrites: these tables only track the explicit v2 submission flow.
ALTER TABLE provider_service_option ADD COLUMN initial_submission_id VARCHAR(36);
CREATE TABLE provider_registration_submission (
  submission_id VARCHAR(36) NOT NULL PRIMARY KEY,
  user_id BIGINT NOT NULL,
  idempotency_key VARCHAR(100) NOT NULL,
  begin_hash VARCHAR(64) NOT NULL,
  service_id BIGINT NOT NULL,
  option_ids_json TEXT NOT NULL,
  resume_legacy BOOLEAN NOT NULL,
  configuration_revision VARCHAR(64) NOT NULL,
  state VARCHAR(20) NOT NULL,
  payload_hash VARCHAR(64),
  receipt_json LONGTEXT,
  expires_at TIMESTAMP(6) NOT NULL,
  created_at TIMESTAMP(6) NOT NULL,
  UNIQUE KEY uk_registration_submission_key (user_id, idempotency_key),
  INDEX ix_registration_submission_expiry (state, expires_at)
);
CREATE TABLE provider_registration_upload (
  upload_id VARCHAR(36) NOT NULL PRIMARY KEY,
  submission_id VARCHAR(36) NOT NULL,
  client_file_id VARCHAR(100) NOT NULL,
  object_key VARCHAR(512) NOT NULL,
  content_type VARCHAR(100) NOT NULL,
  byte_size BIGINT NOT NULL,
  content_hash VARCHAR(64) NOT NULL,
  state VARCHAR(20) NOT NULL,
  UNIQUE KEY uk_registration_upload_retry (submission_id, client_file_id),
  UNIQUE KEY uk_registration_upload_object (object_key),
  CONSTRAINT fk_registration_upload_session FOREIGN KEY (submission_id)
    REFERENCES provider_registration_submission(submission_id)
);
