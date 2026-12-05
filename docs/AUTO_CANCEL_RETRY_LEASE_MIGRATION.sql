-- Apply before deploying the shared auto-cancel worker lease. Verify the column is absent first.
ALTER TABLE booking_request ADD COLUMN auto_cancel_retry_at DATETIME(6) NULL;
