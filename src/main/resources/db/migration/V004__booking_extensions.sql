-- Booking extensions: a request that extends an existing booking (BookingExtensionService).

ALTER TABLE booking_request
    ADD COLUMN extends_job_id bigint DEFAULT NULL,
    ADD INDEX idx_booking_request_extends (extends_job_id);
