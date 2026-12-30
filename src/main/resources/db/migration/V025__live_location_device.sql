-- The device that owns a provider's live location uploads (X-Device-Id). NULL: not bound (older app versions).
ALTER TABLE provider_live_location ADD COLUMN device_id VARCHAR(100) NULL;
