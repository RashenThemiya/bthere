-- Standalone add-card registrations (Genie LKR 1.00 verification page). Additive only.
-- No card number, brand, last 4 or expiry is stored: those stay at Genie. known_card_ids holds Genie token ids only.
CREATE TABLE card_registration (
 registration_id BIGINT NOT NULL AUTO_INCREMENT,
 version BIGINT NULL,
 user_id BIGINT NOT NULL,
 local_id VARCHAR(64) NOT NULL,
 genie_transaction_id VARCHAR(64) NULL,
 funding_mode VARCHAR(20) NOT NULL,
 idempotency_key VARCHAR(100) NULL,
 status VARCHAR(20) NOT NULL,
 card_id VARCHAR(64) NULL,
 known_card_ids TEXT NULL,
 checkout_url VARCHAR(512) NULL,
 expires_at DATETIME(6) NOT NULL,
 completed_at DATETIME(6) NULL,
 created_at DATETIME(6) NOT NULL,
 updated_at DATETIME(6) NULL,
 PRIMARY KEY (registration_id),
 CONSTRAINT uk_card_registration_local UNIQUE (local_id),
 CONSTRAINT uk_card_registration_transaction UNIQUE (genie_transaction_id),
 CONSTRAINT uk_card_registration_user_key UNIQUE (user_id, idempotency_key),
 INDEX idx_card_registration_user_status (user_id, status),
 INDEX idx_card_registration_status_expiry (status, expires_at)
);
