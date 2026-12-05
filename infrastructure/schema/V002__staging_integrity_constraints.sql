-- Staging candidate only: run once immediately after the reviewed empty-schema
-- baseline. Do not run against an existing database without a separate migration
-- review, backup, orphan checks, and an operational rollback plan.
-- MySQL ALTER TABLE implicitly commits; a failure can leave a partial migration.
-- These constraints intentionally use RESTRICT, matching the source SQL files.

CREATE TEMPORARY TABLE bthere_v002_guard (
    ok INT NOT NULL,
    CONSTRAINT bthere_v002_guard_ck CHECK (ok = 1)
);
INSERT INTO bthere_v002_guard (ok)
SELECT CASE WHEN
    (SELECT COUNT(*) FROM bthere_schema_history WHERE version = '001') = 1
    AND (SELECT COUNT(*) FROM bthere_schema_history WHERE version = '002') = 0
    AND (SELECT COUNT(*) FROM booking_offer) = 0
    AND (SELECT COUNT(*) FROM booking_payment_notice) = 0
    AND (SELECT COUNT(*) FROM booking_dispatch_event) = 0
    AND (SELECT COUNT(*) FROM job_rate_condition) = 0
    AND (SELECT COUNT(*) FROM service_option_map_marker_rule) = 0
    AND (SELECT COUNT(*) FROM service_option_map_marker_condition) = 0
    AND (SELECT COUNT(*) FROM service_type_option) = 0
    AND (SELECT COUNT(*) FROM wallet_operation) = 0
    AND (SELECT COUNT(*) FROM wallet_ledger_entry) = 0
    THEN 1 ELSE 0 END;
DROP TEMPORARY TABLE bthere_v002_guard;

ALTER TABLE booking_offer
    ADD CONSTRAINT fk_booking_offer_request FOREIGN KEY (request_id)
        REFERENCES booking_request (request_id) ON DELETE RESTRICT ON UPDATE RESTRICT;
ALTER TABLE booking_payment_notice
    ADD CONSTRAINT fk_booking_notice_request FOREIGN KEY (request_id)
        REFERENCES booking_request (request_id) ON DELETE RESTRICT ON UPDATE RESTRICT;
ALTER TABLE booking_dispatch_event
    ADD CONSTRAINT fk_booking_event_request FOREIGN KEY (request_id)
        REFERENCES booking_request (request_id) ON DELETE RESTRICT ON UPDATE RESTRICT;

ALTER TABLE job_rate_condition
    ADD CONSTRAINT fk_job_rate_condition_field FOREIGN KEY (field_id)
        REFERENCES service_custom_field (field_id) ON DELETE RESTRICT ON UPDATE RESTRICT;
ALTER TABLE service_option_map_marker_rule
    ADD CONSTRAINT fk_marker_rule_service FOREIGN KEY (service_provider_type_id)
        REFERENCES service_provider_type (service_provider_type_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    ADD CONSTRAINT fk_marker_rule_option FOREIGN KEY (option_id)
        REFERENCES service_option (option_id) ON DELETE RESTRICT ON UPDATE RESTRICT;
ALTER TABLE service_option_map_marker_condition
    ADD CONSTRAINT fk_marker_condition_field FOREIGN KEY (field_id)
        REFERENCES service_custom_field (field_id) ON DELETE RESTRICT ON UPDATE RESTRICT;
ALTER TABLE service_type_option
    ADD CONSTRAINT fk_service_type_option_type FOREIGN KEY (service_provider_type_id)
        REFERENCES service_provider_type (service_provider_type_id) ON DELETE RESTRICT ON UPDATE RESTRICT;

ALTER TABLE wallet_operation
    ADD CONSTRAINT ck_wallet_operation_positive CHECK (amount > 0);
ALTER TABLE wallet_ledger_entry
    ADD CONSTRAINT ck_wallet_ledger_nonnegative CHECK (
        wallet_id IS NULL OR (balance_before >= 0 AND balance_after >= 0)
    );

INSERT INTO bthere_schema_history (version, description)
VALUES ('002', 'Documented staging integrity constraints');
