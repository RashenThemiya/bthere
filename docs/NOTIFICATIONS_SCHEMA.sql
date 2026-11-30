-- Notification inbox (MySQL). Hibernate ddl-auto=update applies these automatically; use this
-- only where ddl-auto is disabled. Inspect before applying and skip anything that already exists.

-- The notification table already existed (unused) with notification_id, user_id, title, message,
-- notification_type, reference_type, reference_id, is_read, read_at and created_at. Add the new columns:
ALTER TABLE notification ADD COLUMN audience VARCHAR(20) NULL;   -- CUSTOMER | PROVIDER
ALTER TABLE notification ADD COLUMN event_id BIGINT NULL;        -- booking_dispatch_event.event_id
ALTER TABLE notification ADD COLUMN request_id BIGINT NULL;
ALTER TABLE notification ADD COLUMN job_id BIGINT NULL;

-- One inbox row per booking event, and fast inbox / unread-count reads.
ALTER TABLE notification ADD CONSTRAINT uk_notification_event UNIQUE (event_id);
CREATE INDEX idx_notification_inbox ON notification (user_id, audience, notification_id);
CREATE INDEX idx_notification_unread ON notification (user_id, audience, is_read);

-- Fresh database (only if the table does not exist at all):
-- CREATE TABLE notification (
--     notification_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
--     user_id BIGINT NULL,
--     audience VARCHAR(20) NULL,
--     title VARCHAR(255) NULL,
--     message TEXT NULL,
--     notification_type VARCHAR(255) NULL,
--     reference_type VARCHAR(255) NULL,
--     reference_id BIGINT NULL,
--     event_id BIGINT NULL,
--     request_id BIGINT NULL,
--     job_id BIGINT NULL,
--     is_read BIT NOT NULL,
--     read_at DATETIME(6) NULL,
--     created_at DATETIME(6) NOT NULL,
--     CONSTRAINT uk_notification_event UNIQUE (event_id)
-- );
-- CREATE INDEX idx_notification_inbox ON notification (user_id, audience, notification_id);
-- CREATE INDEX idx_notification_unread ON notification (user_id, audience, is_read);
