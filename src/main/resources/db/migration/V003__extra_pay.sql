-- "Add extra" after a failed provider search (ExtraPayService).
-- Applied by Flyway on databases built from the staging baseline (V001 + V002, baselined as version 2).

ALTER TABLE booking_request_policy
    ADD COLUMN extra_pay_enabled bit(1) NOT NULL DEFAULT b'1',
    ADD COLUMN extra_pay_percentages varchar(100) NOT NULL DEFAULT '5,10,20',
    ADD COLUMN extra_pay_custom_allowed bit(1) NOT NULL DEFAULT b'1',
    ADD COLUMN extra_pay_max_percentage decimal(5,2) NOT NULL DEFAULT 50.00;

ALTER TABLE booking_request
    ADD COLUMN extra_amount decimal(12,2) DEFAULT NULL;

ALTER TABLE job
    ADD COLUMN extra_amount decimal(12,2) DEFAULT NULL;
