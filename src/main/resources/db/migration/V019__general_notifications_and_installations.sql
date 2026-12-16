-- Additive notification navigation, general push work and installation ownership.
ALTER TABLE notification ADD COLUMN offer_id BIGINT NULL;
ALTER TABLE notification ADD COLUMN notice_key VARCHAR(64) NULL;
ALTER TABLE notification ADD COLUMN context_json TEXT NULL;
CREATE UNIQUE INDEX uk_notification_notice_key ON notification(notice_key);
CREATE INDEX ix_notification_retention ON notification(created_at);
CREATE TABLE notification_deduplication (
 notice_key VARCHAR(64) PRIMARY KEY, user_id BIGINT NOT NULL, created_at DATETIME(6) NOT NULL,
 INDEX ix_notice_dedup_retention(created_at)
);
INSERT INTO notification_deduplication(notice_key,user_id,created_at)
 SELECT SHA2(CONCAT(user_id,':',audience,':BOOKING_EVENT:',event_id),256),user_id,created_at
 FROM notification WHERE event_id IS NOT NULL;
CREATE TABLE notification_push_delivery (
 notification_id BIGINT PRIMARY KEY, state VARCHAR(20) NOT NULL, attempts INT NOT NULL DEFAULT 0,
 next_attempt_at DATETIME(6) NOT NULL, expires_at DATETIME(6) NOT NULL, delivered_device_ids VARCHAR(512) NOT NULL,
 INDEX ix_notice_delivery_due(state,next_attempt_at),
 CONSTRAINT fk_notice_delivery_inbox FOREIGN KEY(notification_id) REFERENCES notification(notification_id) ON DELETE CASCADE
);
ALTER TABLE user_device MODIFY COLUMN device_token VARCHAR(4096) NULL;
ALTER TABLE user_device ADD COLUMN token_hash VARCHAR(64) NULL;
ALTER TABLE user_device ADD COLUMN installation_key VARCHAR(64) NULL;
ALTER TABLE user_device ADD COLUMN installation_id VARCHAR(100) NULL;
ALTER TABLE user_device ADD COLUMN app_audience VARCHAR(20) NULL;
ALTER TABLE user_device ADD COLUMN notification_permission VARCHAR(20) NULL;
-- Older duplicate token claims are retired before the uniqueness fence is introduced.
UPDATE user_device d JOIN user_device newer ON d.device_token=newer.device_token AND d.device_id<newer.device_id
 SET d.status='INACTIVE' WHERE d.device_token IS NOT NULL;
UPDATE user_device SET token_hash=SHA2(device_token,256) WHERE status='ACTIVE' AND device_token IS NOT NULL;
CREATE UNIQUE INDEX uk_device_token_hash ON user_device(token_hash);
CREATE UNIQUE INDEX uk_device_installation ON user_device(installation_key);
