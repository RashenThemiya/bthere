-- Apply once before deploying the per-device push retry change. Verify the column is absent first.
-- Back up the database and follow the normal production migration process.
ALTER TABLE booking_dispatch_event ADD COLUMN delivered_device_ids TEXT NULL;
