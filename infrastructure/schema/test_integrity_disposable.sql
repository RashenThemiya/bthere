-- Test data and stored procedures below are for a disposable MySQL database only.
-- Run after V001 and V002, never on a real staging or production database.
DELIMITER //
CREATE PROCEDURE bthere_expect_error(IN statement_text TEXT, IN expected_error INT)
BEGIN
    DECLARE observed_error INT DEFAULT 0;
    BEGIN
        DECLARE CONTINUE HANDLER FOR SQLEXCEPTION
            GET DIAGNOSTICS CONDITION 1 observed_error = MYSQL_ERRNO;
        SET @statement_text = statement_text;
        PREPARE test_stmt FROM @statement_text;
        EXECUTE test_stmt;
        DEALLOCATE PREPARE test_stmt;
    END;
    IF observed_error <> expected_error THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Expected constraint error was not returned';
    END IF;
END//
DELIMITER ;

START TRANSACTION;

INSERT INTO service_provider_type
    (service_provider_type_id, created_at, updated_at, availability_enabled,
     certificate_requires_approval, education_requires_approval, options_required, service_areas_enabled)
VALUES (90001, NOW(), NOW(), 0, 0, 0, 0, 0);
INSERT INTO service_option (option_id, created_at, updated_at, location_enabled, pricing_owner, provider_selection_mode)
VALUES (90001, NOW(), NOW(), 0, 'PLATFORM', 'AUTO');
INSERT INTO service_custom_field (field_id, created_at, updated_at, required, requires_approval)
VALUES (90001, NOW(), NOW(), 0, 0);
INSERT INTO job_rate (rate_id, created_at, updated_at) VALUES (90001, NOW(), NOW());
INSERT INTO service_option_map_marker_rule
    (marker_rule_id, created_at, updated_at, display_order, media_type, object_key, url, status,
     option_id, service_provider_type_id)
VALUES (90001, NOW(), NOW(), 0, 'MAP_MARKER', 'test-key', 'https://example.invalid', 'ACTIVE', 90001, 90001);
INSERT INTO booking_request (request_id, created_at, updated_at, next_candidate, start_attempts)
VALUES (90001, NOW(), NOW(), 0, 0);

-- Existing parents are accepted, and child rows prevent parent deletion.
INSERT INTO booking_offer (offer_id, request_id, created_at) VALUES (90001, 90001, NOW());
INSERT INTO booking_payment_notice (notice_id, request_id) VALUES (90001, 90001);
INSERT INTO booking_dispatch_event (event_id, request_id, delivery_attempts) VALUES (90001, 90001, 0);
INSERT INTO job_rate_condition (rate_id, field_id, choice_value) VALUES (90001, 90001, 'TEST');
INSERT INTO service_option_map_marker_condition (marker_rule_id, field_id, choice_value)
VALUES (90001, 90001, 'TEST');
INSERT INTO service_type_option (option_id, service_provider_type_id, display_order, status)
VALUES (90001, 90001, 0, 'ACTIVE');
INSERT INTO wallet_operation (operation_key, created_at, amount) VALUES ('test-positive', NOW(), 1);
-- MySQL CHECK constraints permit UNKNOWN: these nullable values intentionally mirror the source SQL.
INSERT INTO wallet_operation (operation_key, created_at, amount) VALUES ('test-null', NOW(), NULL);
INSERT INTO wallet_ledger_entry (created_at, operation_id, account_key, bucket, delta, wallet_id, balance_before, balance_after)
VALUES (NOW(), 90001, 'test', 'AVAILABLE', 1, 90001, 0, 1),
       (NOW(), 90001, 'clearing', 'EXTERNAL_CLEARING', -1, NULL, -1, -2),
       (NOW(), 90001, 'nullable', 'AVAILABLE', 0, 90001, NULL, 1);

CALL bthere_expect_error('DELETE FROM booking_request WHERE request_id=90001', 1451);
CALL bthere_expect_error('INSERT INTO booking_offer (request_id,created_at) VALUES (99999,NOW())', 1452);
CALL bthere_expect_error('INSERT INTO booking_payment_notice (request_id) VALUES (99999)', 1452);
CALL bthere_expect_error('INSERT INTO booking_dispatch_event (request_id,delivery_attempts) VALUES (99999,0)', 1452);
CALL bthere_expect_error('INSERT INTO job_rate_condition (rate_id,field_id,choice_value) VALUES (90001,99999,\'TEST\')', 1452);
CALL bthere_expect_error('INSERT INTO service_option_map_marker_rule (created_at,updated_at,display_order,media_type,object_key,url,status,service_provider_type_id) VALUES (NOW(),NOW(),0,\'MAP_MARKER\',\'x\',\'x\',\'ACTIVE\',99999)', 1452);
CALL bthere_expect_error('INSERT INTO service_option_map_marker_rule (created_at,updated_at,display_order,media_type,object_key,url,status,option_id) VALUES (NOW(),NOW(),0,\'MAP_MARKER\',\'x\',\'x\',\'ACTIVE\',99999)', 1452);
CALL bthere_expect_error('INSERT INTO service_option_map_marker_condition (marker_rule_id,field_id,choice_value) VALUES (90001,99999,\'TEST\')', 1452);
CALL bthere_expect_error('INSERT INTO service_type_option (option_id,service_provider_type_id,display_order,status) VALUES (90001,99999,0,\'ACTIVE\')', 1452);
CALL bthere_expect_error('INSERT INTO wallet_operation (operation_key,created_at,amount) VALUES (\'test-negative\',NOW(),-1)', 3819);
CALL bthere_expect_error('INSERT INTO wallet_operation (operation_key,created_at,amount) VALUES (\'test-zero\',NOW(),0)', 3819);
CALL bthere_expect_error('INSERT INTO wallet_ledger_entry (created_at,operation_id,account_key,bucket,delta,wallet_id,balance_before,balance_after) VALUES (NOW(),90001,\'test\',\'AVAILABLE\',-1,90001,0,-1)', 3819);

ROLLBACK;
DROP PROCEDURE bthere_expect_error;
SELECT 'Integrity smoke checks passed' AS result;
