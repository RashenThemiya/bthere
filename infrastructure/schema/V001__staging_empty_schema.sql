-- STAGING CANDIDATE. Use only on a new, empty MySQL 8.4 database.
-- This is schema-only, generated from image local-88d1e0e91dceaf3ac7e7c368.
-- MySQL DDL commits implicitly: failures can leave a partial schema.
-- See ../STAGING_DATABASE_PREPARATION.md before running any migration.
CREATE TEMPORARY TABLE bthere_empty_schema_guard (
    ok INT NOT NULL,
    CONSTRAINT bthere_empty_schema_guard_ck CHECK (ok = 1)
);
INSERT INTO bthere_empty_schema_guard (ok)
SELECT CASE WHEN DATABASE() IS NOT NULL AND COUNT(*) = 0 THEN 1 ELSE 0 END
FROM information_schema.tables WHERE table_schema = DATABASE();
DROP TEMPORARY TABLE bthere_empty_schema_guard;
/*!40101 SET @OLD_CHARACTER_SET_CLIENT=@@CHARACTER_SET_CLIENT */;
/*!40101 SET @OLD_CHARACTER_SET_RESULTS=@@CHARACTER_SET_RESULTS */;
/*!40101 SET @OLD_COLLATION_CONNECTION=@@COLLATION_CONNECTION */;
/*!50503 SET NAMES utf8mb4 */;
/*!40103 SET @OLD_TIME_ZONE=@@TIME_ZONE */;
/*!40103 SET TIME_ZONE='+00:00' */;
/*!40014 SET @OLD_UNIQUE_CHECKS=@@UNIQUE_CHECKS, UNIQUE_CHECKS=0 */;
/*!40014 SET @OLD_FOREIGN_KEY_CHECKS=@@FOREIGN_KEY_CHECKS, FOREIGN_KEY_CHECKS=0 */;
/*!40101 SET @OLD_SQL_MODE=@@SQL_MODE, SQL_MODE='NO_AUTO_VALUE_ON_ZERO' */;
/*!40111 SET @OLD_SQL_NOTES=@@SQL_NOTES, SQL_NOTES=0 */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `account_deletion_request` (
  `request_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `cancelled_at` datetime(6) DEFAULT NULL,
  `completed_at` datetime(6) DEFAULT NULL,
  `last_blocked_at` datetime(6) DEFAULT NULL,
  `last_blockers` varchar(255) DEFAULT NULL,
  `reason` varchar(500) DEFAULT NULL,
  `requested_at` datetime(6) NOT NULL,
  `scheduled_for` datetime(6) NOT NULL,
  `status` varchar(20) NOT NULL,
  `user_id` bigint NOT NULL,
  PRIMARY KEY (`request_id`),
  KEY `idx_account_deletion_user` (`user_id`),
  KEY `idx_account_deletion_due` (`status`,`scheduled_for`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `audit_log` (
  `audit_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `action` varchar(255) DEFAULT NULL,
  `entity_id` bigint DEFAULT NULL,
  `entity_type` varchar(255) DEFAULT NULL,
  `ip_address` varchar(255) DEFAULT NULL,
  `new_value` json DEFAULT NULL,
  `old_value` json DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  PRIMARY KEY (`audit_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `bank` (
  `bank_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `account_number_max_length` int NOT NULL,
  `account_number_min_length` int NOT NULL,
  `branch_required` tinyint(1) NOT NULL DEFAULT '1',
  `code` varchar(10) NOT NULL,
  `country_code` varchar(2) NOT NULL,
  `display_order` int DEFAULT NULL,
  `name` varchar(100) NOT NULL,
  `status` varchar(20) NOT NULL,
  PRIMARY KEY (`bank_id`),
  UNIQUE KEY `uk_bank_country_code` (`country_code`,`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `bank_account_detail` (
  `method_id` bigint NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `account_holder_name` varchar(100) NOT NULL,
  `account_number_ciphertext` text NOT NULL,
  `account_number_fingerprint` varchar(64) NOT NULL,
  `account_number_last4` varchar(4) NOT NULL,
  `bank_id` bigint NOT NULL,
  `branch_id` bigint DEFAULT NULL,
  `country_code` varchar(2) NOT NULL,
  `currency_code` varchar(3) NOT NULL,
  `market_id` bigint NOT NULL,
  `rejection_reason` varchar(500) DEFAULT NULL,
  `reviewed_at` datetime(6) DEFAULT NULL,
  `reviewed_by_user_id` bigint DEFAULT NULL,
  `submitted_at` datetime(6) NOT NULL,
  PRIMARY KEY (`method_id`),
  KEY `idx_bank_account_fingerprint` (`account_number_fingerprint`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `bank_branch` (
  `branch_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `bank_id` bigint NOT NULL,
  `city` varchar(100) DEFAULT NULL,
  `code` varchar(10) NOT NULL,
  `name` varchar(150) NOT NULL,
  `status` varchar(20) NOT NULL,
  PRIMARY KEY (`branch_id`),
  UNIQUE KEY `uk_bank_branch_code` (`bank_id`,`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `bonus_campaign` (
  `bonus_campaign_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `bonus_amount` decimal(38,2) DEFAULT NULL,
  `bonus_type` varchar(255) DEFAULT NULL,
  `currency_code` varchar(255) DEFAULT NULL,
  `description` text,
  `end_at` datetime(6) DEFAULT NULL,
  `expiry_days` int DEFAULT NULL,
  `market_id` bigint DEFAULT NULL,
  `max_claims_per_user` int DEFAULT NULL,
  `max_total_claims` int DEFAULT NULL,
  `minimum_job_amount` decimal(38,2) DEFAULT NULL,
  `name` varchar(255) DEFAULT NULL,
  `start_at` datetime(6) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `target_type` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`bonus_campaign_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `booking_dispatch_event` (
  `event_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) DEFAULT NULL,
  `delivered_device_ids` text,
  `delivery_attempts` int NOT NULL,
  `delivery_status` varchar(255) DEFAULT NULL,
  `event_type` varchar(255) DEFAULT NULL,
  `expires_at` datetime(6) DEFAULT NULL,
  `job_id` bigint DEFAULT NULL,
  `next_delivery_at` datetime(6) DEFAULT NULL,
  `offer_id` bigint DEFAULT NULL,
  `request_id` bigint DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  PRIMARY KEY (`event_id`),
  KEY `idx_booking_event_user` (`user_id`,`event_id`),
  KEY `idx_booking_event_delivery` (`delivery_status`,`next_delivery_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `booking_offer` (
  `offer_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `currency_code` varchar(255) DEFAULT NULL,
  `expires_at` datetime(6) DEFAULT NULL,
  `platform_fee` decimal(38,2) DEFAULT NULL,
  `platform_fee_percentage` decimal(38,2) DEFAULT NULL,
  `provider_earnings` decimal(38,2) DEFAULT NULL,
  `provider_id` bigint DEFAULT NULL,
  `provider_location_id` bigint DEFAULT NULL,
  `quoted_amount` decimal(38,2) DEFAULT NULL,
  `request_id` bigint DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`offer_id`),
  KEY `idx_booking_offer_request` (`request_id`,`status`,`expires_at`),
  KEY `idx_booking_offer_provider` (`provider_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `booking_payment_notice` (
  `notice_id` bigint NOT NULL AUTO_INCREMENT,
  `payment_id` varchar(100) DEFAULT NULL,
  `payment_order_id` varchar(100) DEFAULT NULL,
  `received_at` datetime(6) DEFAULT NULL,
  `request_id` bigint DEFAULT NULL,
  `status_code` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`notice_id`),
  UNIQUE KEY `uk_booking_payment_notice` (`payment_id`,`status_code`),
  KEY `idx_booking_notice_order` (`payment_order_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `booking_request` (
  `request_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `auto_cancel_retry_at` datetime(6) DEFAULT NULL,
  `candidates_json` longtext,
  `checkout_json` text,
  `checkout_method` varchar(255) DEFAULT NULL,
  `code_expires_at` datetime(6) DEFAULT NULL,
  `confirmation_expires_at` datetime(6) DEFAULT NULL,
  `currency_code` varchar(255) DEFAULT NULL,
  `expires_at` datetime(6) DEFAULT NULL,
  `gateway_payment_id` varchar(100) DEFAULT NULL,
  `idempotency_key` varchar(100) DEFAULT NULL,
  `job_id` bigint DEFAULT NULL,
  `market_id` bigint DEFAULT NULL,
  `next_candidate` int NOT NULL,
  `option_id` bigint DEFAULT NULL,
  `outcome_reason` varchar(255) DEFAULT NULL,
  `payload_hash` varchar(255) DEFAULT NULL,
  `payload_json` longtext,
  `payment_deadline_limit` datetime(6) DEFAULT NULL,
  `payment_funding_mode` varchar(255) DEFAULT NULL,
  `payment_order_id` varchar(100) DEFAULT NULL,
  `payment_retry_started_at` datetime(6) DEFAULT NULL,
  `payment_started_at` datetime(6) DEFAULT NULL,
  `payment_status` varchar(255) DEFAULT NULL,
  `platform_fee` decimal(38,2) DEFAULT NULL,
  `platform_fee_percentage` decimal(5,2) DEFAULT NULL,
  `provider_earnings` decimal(38,2) DEFAULT NULL,
  `quoted_amount` decimal(38,2) DEFAULT NULL,
  `refund_policy_id` bigint DEFAULT NULL,
  `retry_of_request_id` bigint DEFAULT NULL,
  `selection_mode` varchar(255) DEFAULT NULL,
  `settlement_operation_id` bigint DEFAULT NULL,
  `settlement_status` varchar(255) DEFAULT NULL,
  `start_attempts` int NOT NULL,
  `start_code` varchar(255) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  `version` bigint DEFAULT NULL,
  PRIMARY KEY (`request_id`),
  UNIQUE KEY `uk_booking_request_key` (`user_id`,`idempotency_key`),
  UNIQUE KEY `uk_booking_request_order` (`payment_order_id`),
  UNIQUE KEY `UKa7y9a2sq1k114pu3jgtathafi` (`job_id`),
  KEY `idx_booking_request_status` (`status`,`expires_at`),
  KEY `idx_booking_request_confirmation` (`status`,`confirmation_expires_at`),
  KEY `idx_booking_request_payment` (`status`,`payment_started_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `booking_request_policy` (
  `option_id` bigint NOT NULL,
  `confirmation_timeout_seconds` int NOT NULL,
  `enabled` bit(1) NOT NULL,
  `matching_timeout_seconds` int NOT NULL,
  `maximum_radius_km` decimal(38,2) DEFAULT NULL,
  `minimum_notice_minutes` int NOT NULL,
  `offer_group_size` int NOT NULL,
  `offer_timeout_seconds` int NOT NULL,
  PRIMARY KEY (`option_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `care_requirement_type` (
  `requirement_type_id` bigint NOT NULL AUTO_INCREMENT,
  `description` varchar(255) DEFAULT NULL,
  `name` varchar(255) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`requirement_type_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `caregiver_job_detail` (
  `caregiver_job_detail_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `bed_number` varchar(255) DEFAULT NULL,
  `care_type` varchar(255) DEFAULT NULL,
  `hospital_id` bigint DEFAULT NULL,
  `job_id` bigint DEFAULT NULL,
  `patient_id` bigint DEFAULT NULL,
  `special_instruction` text,
  `ward_number` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`caregiver_job_detail_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `chat_attachment` (
  `attachment_id` bigint NOT NULL AUTO_INCREMENT,
  `attached_at` datetime(6) DEFAULT NULL,
  `client_upload_id` varchar(64) DEFAULT NULL,
  `created_at` datetime(6) NOT NULL,
  `file_name` varchar(150) NOT NULL,
  `height` int DEFAULT NULL,
  `job_id` bigint NOT NULL,
  `message_id` bigint DEFAULT NULL,
  `mime_type` varchar(50) NOT NULL,
  `sha256` varchar(64) NOT NULL,
  `size_bytes` bigint NOT NULL,
  `storage_key` varchar(300) NOT NULL,
  `uploader_user_id` bigint NOT NULL,
  `width` int DEFAULT NULL,
  PRIMARY KEY (`attachment_id`),
  UNIQUE KEY `uk_chat_attachment_client` (`uploader_user_id`,`client_upload_id`),
  KEY `idx_chat_attachment_message` (`message_id`),
  KEY `idx_chat_attachment_uploader` (`uploader_user_id`,`created_at`),
  KEY `idx_chat_attachment_unsent` (`message_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `chat_message` (
  `message_id` bigint NOT NULL AUTO_INCREMENT,
  `body_ciphertext` text NOT NULL,
  `client_message_id` varchar(64) DEFAULT NULL,
  `contact_info_hidden` bit(1) NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `delivery_tracked` bit(1) DEFAULT NULL,
  `job_id` bigint NOT NULL,
  `sender_provider_id` bigint DEFAULT NULL,
  `sender_role` varchar(20) NOT NULL,
  `sender_user_id` bigint NOT NULL,
  PRIMARY KEY (`message_id`),
  UNIQUE KEY `uk_chat_message_client` (`sender_user_id`,`client_message_id`),
  KEY `idx_chat_message_job` (`job_id`,`message_id`),
  KEY `idx_chat_message_sender` (`sender_user_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `chat_read_state` (
  `read_state_id` bigint NOT NULL AUTO_INCREMENT,
  `job_id` bigint NOT NULL,
  `last_delivered_message_id` bigint DEFAULT NULL,
  `last_read_message_id` bigint NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `user_id` bigint NOT NULL,
  PRIMARY KEY (`read_state_id`),
  UNIQUE KEY `uk_chat_read_state` (`job_id`,`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `customer` (
  `customer_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `address_line1` varchar(255) DEFAULT NULL,
  `address_line2` varchar(255) DEFAULT NULL,
  `city` varchar(255) DEFAULT NULL,
  `country` varchar(255) DEFAULT NULL,
  `district` varchar(255) DEFAULT NULL,
  `first_name` varchar(255) DEFAULT NULL,
  `last_name` varchar(255) DEFAULT NULL,
  `postal_code` varchar(255) DEFAULT NULL,
  `profile_photo` varchar(255) DEFAULT NULL,
  `province` varchar(255) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  PRIMARY KEY (`customer_id`),
  UNIQUE KEY `uk_customer_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `customer_eligibility_rule` (
  `rule_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `date_of_birth_code` varchar(255) DEFAULT NULL,
  `enabled` bit(1) NOT NULL,
  `minimum_age` int DEFAULT NULL,
  `option_id` bigint DEFAULT NULL,
  `required_codes_json` text,
  `requires_verified_date_of_birth` bit(1) NOT NULL,
  `row_version` bigint DEFAULT NULL,
  `scope` varchar(255) DEFAULT NULL,
  `service_type_id` bigint DEFAULT NULL,
  `target_key` varchar(255) NOT NULL,
  PRIMARY KEY (`rule_id`),
  UNIQUE KEY `UKjtpjnpu0fke3t5dmymc9m74y7` (`target_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `customer_requirement` (
  `requirement_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `allowed_file_types_json` text,
  `blocks_booking` bit(1) NOT NULL,
  `choices_json` text,
  `code` varchar(100) NOT NULL,
  `definition_version` int DEFAULT NULL,
  `description` varchar(1000) DEFAULT NULL,
  `display_order` int DEFAULT NULL,
  `evidence_codes_json` text,
  `field_type` varchar(255) DEFAULT NULL,
  `label` varchar(200) NOT NULL,
  `maximum_file_size_mb` int DEFAULT NULL,
  `maximum_files` int DEFAULT NULL,
  `minimum_files` int DEFAULT NULL,
  `required` bit(1) NOT NULL,
  `row_version` bigint DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `targets_json` text,
  `verification_mode` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`requirement_id`),
  UNIQUE KEY `UKc9vej8wjmhv153qee4b9lutu` (`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `customer_requirement_submission` (
  `submission_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `answer_version` int DEFAULT NULL,
  `customer_id` bigint NOT NULL,
  `definition_version` int DEFAULT NULL,
  `evidence_versions_json` text,
  `expires_on` date DEFAULT NULL,
  `rejection_reason` varchar(1000) DEFAULT NULL,
  `requirement_id` bigint NOT NULL,
  `reviewed_at` datetime(6) DEFAULT NULL,
  `reviewed_by` bigint DEFAULT NULL,
  `row_version` bigint DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `value_json` text,
  PRIMARY KEY (`submission_id`),
  UNIQUE KEY `UKlgoeigvnkcdngj5o3kauxx1nr` (`customer_id`,`requirement_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `document_type` (
  `document_type_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `description` varchar(255) DEFAULT NULL,
  `expiry_date_mode` varchar(255) DEFAULT NULL,
  `has_expiry` bit(1) NOT NULL,
  `is_required` bit(1) NOT NULL,
  `issued_date_mode` varchar(255) DEFAULT NULL,
  `name` varchar(255) DEFAULT NULL,
  `parts_json` longtext,
  `status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`document_type_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `emergency_event` (
  `emergency_event_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `acknowledged_by` bigint DEFAULT NULL,
  `description` text,
  `emergency_type` varchar(255) DEFAULT NULL,
  `job_id` bigint DEFAULT NULL,
  `latitude` decimal(38,2) DEFAULT NULL,
  `longitude` decimal(38,2) DEFAULT NULL,
  `resolved_at` datetime(6) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `triggered_by_user_id` bigint DEFAULT NULL,
  PRIMARY KEY (`emergency_event_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `favorite_service_provider` (
  `favorite_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `customer_id` bigint DEFAULT NULL,
  `service_provider_id` bigint DEFAULT NULL,
  PRIMARY KEY (`favorite_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `gateway_intent` (
  `intent_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `amount` decimal(19,4) DEFAULT NULL,
  `currency_code` varchar(255) DEFAULT NULL,
  `job_id` bigint DEFAULT NULL,
  `method_id` bigint DEFAULT NULL,
  `provider` varchar(255) DEFAULT NULL,
  `purpose` varchar(255) DEFAULT NULL,
  `request_hash` varchar(64) NOT NULL,
  `request_key` varchar(64) NOT NULL,
  `status` varchar(255) DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  `version` bigint DEFAULT NULL,
  PRIMARY KEY (`intent_id`),
  UNIQUE KEY `UKf2fg1qrvkfaokd7jnpnqu72h4` (`user_id`,`provider`,`request_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `government_tax` (
  `tax_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `effective_from` date DEFAULT NULL,
  `effective_to` date DEFAULT NULL,
  `market_id` bigint DEFAULT NULL,
  `rate` decimal(38,2) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `tax_name` varchar(255) DEFAULT NULL,
  `tax_number` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`tax_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `help_faq` (
  `faq_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `answer` text NOT NULL,
  `audience` varchar(20) NOT NULL,
  `category` varchar(50) DEFAULT NULL,
  `language` varchar(8) NOT NULL,
  `market_id` bigint DEFAULT NULL,
  `question` varchar(300) NOT NULL,
  `sort_order` int NOT NULL,
  `status` varchar(20) NOT NULL,
  PRIMARY KEY (`faq_id`),
  KEY `idx_help_faq_lookup` (`status`,`language`,`market_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `hospital` (
  `hospital_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `address_line1` varchar(255) DEFAULT NULL,
  `address_line2` varchar(255) DEFAULT NULL,
  `city` varchar(255) DEFAULT NULL,
  `district` varchar(255) DEFAULT NULL,
  `latitude` decimal(38,2) DEFAULT NULL,
  `longitude` decimal(38,2) DEFAULT NULL,
  `market_id` bigint DEFAULT NULL,
  `name` varchar(255) DEFAULT NULL,
  `phone_number` varchar(255) DEFAULT NULL,
  `postal_code` varchar(255) DEFAULT NULL,
  `province` varchar(255) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`hospital_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `job` (
  `job_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `actual_amount` decimal(38,2) DEFAULT NULL,
  `actual_end_datetime` datetime(6) DEFAULT NULL,
  `actual_start_datetime` datetime(6) DEFAULT NULL,
  `address_line1` varchar(255) DEFAULT NULL,
  `address_line2` varchar(255) DEFAULT NULL,
  `assigned_service_provider_id` bigint DEFAULT NULL,
  `capacity_used` int DEFAULT NULL,
  `city` varchar(255) DEFAULT NULL,
  `completion_confirmed_at` datetime(6) DEFAULT NULL,
  `country` varchar(255) DEFAULT NULL,
  `currency_code` varchar(255) DEFAULT NULL,
  `customer_id` bigint DEFAULT NULL,
  `customer_note` text,
  `delivery_mode` varchar(255) DEFAULT NULL,
  `destination_address` varchar(255) DEFAULT NULL,
  `destination_latitude` decimal(38,2) DEFAULT NULL,
  `destination_longitude` decimal(38,2) DEFAULT NULL,
  `discount_amount` decimal(38,2) DEFAULT NULL,
  `district` varchar(255) DEFAULT NULL,
  `estimated_distance_km` decimal(38,2) DEFAULT NULL,
  `estimated_duration_minutes` int DEFAULT NULL,
  `expected_amount` decimal(38,2) DEFAULT NULL,
  `expected_end_datetime` datetime(6) DEFAULT NULL,
  `fulfillment_model` varchar(255) DEFAULT NULL,
  `job_status` varchar(255) DEFAULT NULL,
  `latitude` decimal(38,2) DEFAULT NULL,
  `location_instructions` varchar(1000) DEFAULT NULL,
  `location_type` varchar(255) DEFAULT NULL,
  `longitude` decimal(38,2) DEFAULT NULL,
  `market_id` bigint DEFAULT NULL,
  `meeting_point_name` varchar(255) DEFAULT NULL,
  `payment_method` varchar(255) DEFAULT NULL,
  `payment_status` varchar(255) DEFAULT NULL,
  `platform_fee` decimal(38,2) DEFAULT NULL,
  `platform_fee_percentage` decimal(5,2) DEFAULT NULL,
  `postal_code` varchar(255) DEFAULT NULL,
  `pricing_selections_json` text,
  `pricing_snapshot_json` text,
  `provider_earnings` decimal(38,2) DEFAULT NULL,
  `provider_location_id` bigint DEFAULT NULL,
  `province` varchar(255) DEFAULT NULL,
  `rate_id` bigint DEFAULT NULL,
  `scheduling_model` varchar(255) DEFAULT NULL,
  `service_option_id` bigint DEFAULT NULL,
  `service_provider_type_id` bigint DEFAULT NULL,
  `start_datetime` datetime(6) DEFAULT NULL,
  `tax_amount` decimal(38,2) DEFAULT NULL,
  `total_amount` decimal(38,2) DEFAULT NULL,
  PRIMARY KEY (`job_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `job_attendance` (
  `attendance_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `check_in_latitude` decimal(38,2) DEFAULT NULL,
  `check_in_longitude` decimal(38,2) DEFAULT NULL,
  `check_in_time` datetime(6) DEFAULT NULL,
  `check_out_latitude` decimal(38,2) DEFAULT NULL,
  `check_out_longitude` decimal(38,2) DEFAULT NULL,
  `check_out_time` datetime(6) DEFAULT NULL,
  `job_id` bigint DEFAULT NULL,
  `service_provider_id` bigint DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `worked_minutes` int DEFAULT NULL,
  PRIMARY KEY (`attendance_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `job_cancellation` (
  `cancellation_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `cancellation_fee` decimal(38,2) DEFAULT NULL,
  `cancelled_by` varchar(20) DEFAULT NULL,
  `cancelled_by_user_id` bigint DEFAULT NULL,
  `currency_code` varchar(3) DEFAULT NULL,
  `job_id` bigint DEFAULT NULL,
  `minutes_before_start` bigint DEFAULT NULL,
  `note` text,
  `paid_amount` decimal(38,2) DEFAULT NULL,
  `penalty_amount` decimal(38,2) DEFAULT NULL,
  `penalty_id` bigint DEFAULT NULL,
  `penalty_waived` bit(1) NOT NULL,
  `platform_amount` decimal(38,2) DEFAULT NULL,
  `provider_amount` decimal(38,2) DEFAULT NULL,
  `provider_suspended` bit(1) NOT NULL,
  `reason` varchar(255) DEFAULT NULL,
  `refund_amount` decimal(38,2) DEFAULT NULL,
  `refund_destination` varchar(20) DEFAULT NULL,
  `refund_percentage` decimal(5,2) DEFAULT NULL,
  `refund_policy_id` bigint DEFAULT NULL,
  `refund_policy_version` int DEFAULT NULL,
  `refund_tier_name` varchar(100) DEFAULT NULL,
  `request_id` bigint DEFAULT NULL,
  `wallet_operation_id` bigint DEFAULT NULL,
  PRIMARY KEY (`cancellation_id`),
  UNIQUE KEY `uk_job_cancellation_job` (`job_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `job_care_requirement` (
  `job_care_requirement_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `job_id` bigint DEFAULT NULL,
  `note` varchar(255) DEFAULT NULL,
  `requirement_type_id` bigint DEFAULT NULL,
  PRIMARY KEY (`job_care_requirement_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `job_custom_field_answer` (
  `answer_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `field_code` varchar(255) DEFAULT NULL,
  `field_id` bigint DEFAULT NULL,
  `field_label` varchar(255) DEFAULT NULL,
  `field_version` int DEFAULT NULL,
  `job_id` bigint DEFAULT NULL,
  `value_json` text NOT NULL,
  PRIMARY KEY (`answer_id`),
  UNIQUE KEY `uk_job_custom_field_answer` (`job_id`,`field_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `job_issue` (
  `issue_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `assigned_admin_id` bigint DEFAULT NULL,
  `description` text,
  `issue_type` varchar(255) DEFAULT NULL,
  `job_id` bigint DEFAULT NULL,
  `reported_by_user_id` bigint DEFAULT NULL,
  `resolution` text,
  `resolved_at` datetime(6) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`issue_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `job_offer` (
  `offer_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `expires_at` datetime(6) DEFAULT NULL,
  `job_id` bigint DEFAULT NULL,
  `offered_at` datetime(6) DEFAULT NULL,
  `responded_at` datetime(6) DEFAULT NULL,
  `service_provider_id` bigint DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `viewed_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`offer_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `job_provider_assignment` (
  `job_provider_assignment_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `job_id` bigint DEFAULT NULL,
  `service_provider_id` bigint DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`job_provider_assignment_id`),
  UNIQUE KEY `uk_job_provider_assignment` (`job_id`,`service_provider_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `job_provider_tracking` (
  `tracking_id` bigint NOT NULL AUTO_INCREMENT,
  `arrived_at` datetime(6) DEFAULT NULL,
  `job_id` bigint NOT NULL,
  `journey_started_at` datetime(6) NOT NULL,
  `service_provider_id` bigint NOT NULL,
  `start_mode` varchar(10) NOT NULL,
  PRIMARY KEY (`tracking_id`),
  UNIQUE KEY `uk_job_provider_tracking` (`job_id`,`service_provider_id`),
  KEY `idx_job_provider_tracking_provider` (`service_provider_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `job_rate` (
  `rate_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `area_latitude` decimal(38,2) DEFAULT NULL,
  `area_longitude` decimal(38,2) DEFAULT NULL,
  `area_radius_km` decimal(38,2) DEFAULT NULL,
  `base_fare` decimal(38,2) DEFAULT NULL,
  `billing_type` varchar(255) DEFAULT NULL,
  `currency_code` varchar(255) DEFAULT NULL,
  `duration_minutes` int DEFAULT NULL,
  `effective_from` datetime(6) DEFAULT NULL,
  `effective_to` datetime(6) DEFAULT NULL,
  `geographical_area_name` varchar(255) DEFAULT NULL,
  `market_id` bigint DEFAULT NULL,
  `minimum_fare` decimal(38,2) DEFAULT NULL,
  `platform_fee_percentage` decimal(5,2) DEFAULT NULL,
  `price_per_km` decimal(38,2) DEFAULT NULL,
  `rate` decimal(38,2) DEFAULT NULL,
  `service_option_id` bigint DEFAULT NULL,
  `service_provider_type_id` bigint DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`rate_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `job_rate_condition` (
  `rate_id` bigint NOT NULL,
  `choice_value` varchar(255) NOT NULL,
  `field_id` bigint NOT NULL,
  UNIQUE KEY `uk_job_rate_condition_field` (`rate_id`,`field_id`),
  CONSTRAINT `FK95ohkn05rjngxwrg8fjsraxk4` FOREIGN KEY (`rate_id`) REFERENCES `job_rate` (`rate_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `legal_document` (
  `document_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `audience` varchar(20) NOT NULL,
  `content` longtext,
  `effective_date` date NOT NULL,
  `language` varchar(8) NOT NULL,
  `market_id` bigint DEFAULT NULL,
  `published_at` datetime(6) DEFAULT NULL,
  `row_version` bigint DEFAULT NULL,
  `status` varchar(20) NOT NULL,
  `title` varchar(200) NOT NULL,
  `type` varchar(30) NOT NULL,
  `url` varchar(500) DEFAULT NULL,
  `version` varchar(30) NOT NULL,
  PRIMARY KEY (`document_id`),
  KEY `idx_legal_document_lookup` (`type`,`status`,`language`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `login_history` (
  `login_history_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `failure_reason` varchar(255) DEFAULT NULL,
  `ip_address` varchar(255) DEFAULT NULL,
  `provider` varchar(255) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `user_agent` varchar(1024) DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  PRIMARY KEY (`login_history_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `market` (
  `market_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `country_code` varchar(255) DEFAULT NULL,
  `default_currency` varchar(255) DEFAULT NULL,
  `locale` varchar(255) DEFAULT NULL,
  `name` varchar(255) DEFAULT NULL,
  `phone_country_code` varchar(255) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `timezone` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`market_id`),
  UNIQUE KEY `uk_market_country` (`country_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `market_banner` (
  `banner_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `audience` varchar(20) NOT NULL,
  `created_by` bigint DEFAULT NULL,
  `ends_at` datetime(6) DEFAULT NULL,
  `image_key` varchar(200) NOT NULL,
  `link_type` varchar(20) NOT NULL,
  `link_url` varchar(500) DEFAULT NULL,
  `market_id` bigint NOT NULL,
  `option_id` bigint DEFAULT NULL,
  `service_type_id` bigint DEFAULT NULL,
  `sort_order` int NOT NULL,
  `starts_at` datetime(6) DEFAULT NULL,
  `status` varchar(20) NOT NULL,
  `subtitle` varchar(250) DEFAULT NULL,
  `title` varchar(120) NOT NULL,
  `updated_by` bigint DEFAULT NULL,
  PRIMARY KEY (`banner_id`),
  KEY `idx_market_banner_market` (`market_id`,`status`,`sort_order`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `market_service_offering` (
  `offering_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `currency_code` varchar(255) DEFAULT NULL,
  `market_id` bigint DEFAULT NULL,
  `service_provider_type_id` bigint DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`offering_id`),
  UNIQUE KEY `uk_market_service_offering` (`market_id`,`service_provider_type_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `no_show_claim` (
  `claim_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `accuracy_meters` int DEFAULT NULL,
  `call_attempts` int DEFAULT NULL,
  `cancellation_id` bigint DEFAULT NULL,
  `currency_code` varchar(3) DEFAULT NULL,
  `customer_note` text,
  `customer_responded_at` datetime(6) DEFAULT NULL,
  `customer_user_id` bigint NOT NULL,
  `decided_at` datetime(6) DEFAULT NULL,
  `decided_by_user_id` bigint DEFAULT NULL,
  `decision_reason` text,
  `device_captured_at` datetime(6) DEFAULT NULL,
  `distance_flagged` bit(1) NOT NULL,
  `distance_meters` int DEFAULT NULL,
  `job_id` bigint NOT NULL,
  `latitude` decimal(10,7) NOT NULL,
  `longitude` decimal(10,7) NOT NULL,
  `minutes_after_start` bigint DEFAULT NULL,
  `penalty_amount` decimal(38,2) DEFAULT NULL,
  `penalty_id` bigint DEFAULT NULL,
  `photo_key` varchar(300) NOT NULL,
  `photo_uploaded_at` datetime(6) DEFAULT NULL,
  `platform_amount` decimal(38,2) DEFAULT NULL,
  `provider_amount` decimal(38,2) DEFAULT NULL,
  `provider_note` text,
  `provider_user_id` bigint NOT NULL,
  `refund_amount` decimal(38,2) DEFAULT NULL,
  `refund_percentage` decimal(5,2) DEFAULT NULL,
  `request_id` bigint NOT NULL,
  `service_provider_id` bigint NOT NULL,
  `status` varchar(20) NOT NULL,
  `submitted_at` datetime(6) NOT NULL,
  PRIMARY KEY (`claim_id`),
  UNIQUE KEY `uk_no_show_claim_job` (`job_id`),
  KEY `idx_no_show_claim_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `notification` (
  `notification_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `audience` varchar(20) DEFAULT NULL,
  `event_id` bigint DEFAULT NULL,
  `is_read` bit(1) NOT NULL,
  `job_id` bigint DEFAULT NULL,
  `message` text,
  `notification_type` varchar(255) DEFAULT NULL,
  `read_at` datetime(6) DEFAULT NULL,
  `reference_id` bigint DEFAULT NULL,
  `reference_type` varchar(255) DEFAULT NULL,
  `request_id` bigint DEFAULT NULL,
  `title` varchar(255) DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  PRIMARY KEY (`notification_id`),
  UNIQUE KEY `uk_notification_event` (`event_id`),
  KEY `idx_notification_inbox` (`user_id`,`audience`,`notification_id`),
  KEY `idx_notification_unread` (`user_id`,`audience`,`is_read`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `patient` (
  `patient_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `customer_id` bigint DEFAULT NULL,
  `date_of_birth` date DEFAULT NULL,
  `emergency_contact_name` varchar(255) DEFAULT NULL,
  `emergency_contact_phone` varchar(255) DEFAULT NULL,
  `first_name` varchar(255) DEFAULT NULL,
  `gender` varchar(255) DEFAULT NULL,
  `last_name` varchar(255) DEFAULT NULL,
  `mobility_level` varchar(255) DEFAULT NULL,
  `special_notes` text,
  PRIMARY KEY (`patient_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `payment` (
  `payment_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `currency_code` varchar(255) DEFAULT NULL,
  `customer_id` bigint DEFAULT NULL,
  `discount_amount` decimal(38,2) DEFAULT NULL,
  `job_id` bigint DEFAULT NULL,
  `market_id` bigint DEFAULT NULL,
  `paid_at` datetime(6) DEFAULT NULL,
  `payment_method` varchar(255) DEFAULT NULL,
  `payment_provider` varchar(255) DEFAULT NULL,
  `payment_status` varchar(255) DEFAULT NULL,
  `platform_fee` decimal(38,2) DEFAULT NULL,
  `subtotal` decimal(38,2) DEFAULT NULL,
  `tax_amount` decimal(38,2) DEFAULT NULL,
  `total_amount` decimal(38,2) DEFAULT NULL,
  `transaction_reference` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`payment_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `payment_gateway_settings` (
  `settings_id` bigint NOT NULL,
  `provider` varchar(16) NOT NULL,
  `version` bigint DEFAULT NULL,
  PRIMARY KEY (`settings_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `payment_instrument` (
  `method_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `brand` varchar(20) DEFAULT NULL,
  `display_label` varchar(255) DEFAULT NULL,
  `provider` varchar(255) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `type` varchar(255) DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  PRIMARY KEY (`method_id`),
  UNIQUE KEY `UKedcnxsa91yajd9h9bdmbokgqh` (`user_id`,`provider`,`type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `payment_transaction` (
  `payment_transaction_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `amount` decimal(38,2) DEFAULT NULL,
  `gateway_response` json DEFAULT NULL,
  `payment_id` bigint DEFAULT NULL,
  `provider_reference` varchar(255) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `transaction_type` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`payment_transaction_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `permission` (
  `permission_id` bigint NOT NULL AUTO_INCREMENT,
  `code` varchar(255) DEFAULT NULL,
  `description` varchar(255) DEFAULT NULL,
  `name` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`permission_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `promo_code` (
  `promo_code_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `code` varchar(255) DEFAULT NULL,
  `promotion_id` bigint DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`promo_code_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `promo_redemption` (
  `redemption_id` bigint NOT NULL AUTO_INCREMENT,
  `discount_amount` decimal(38,2) DEFAULT NULL,
  `job_id` bigint DEFAULT NULL,
  `promo_code_id` bigint DEFAULT NULL,
  `redeemed_at` datetime(6) DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  PRIMARY KEY (`redemption_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `promotion` (
  `promotion_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `currency_code` varchar(255) DEFAULT NULL,
  `description` text,
  `discount_type` varchar(255) DEFAULT NULL,
  `discount_value` decimal(38,2) DEFAULT NULL,
  `end_at` datetime(6) DEFAULT NULL,
  `market_id` bigint DEFAULT NULL,
  `maximum_discount_amount` decimal(38,2) DEFAULT NULL,
  `minimum_order_amount` decimal(38,2) DEFAULT NULL,
  `name` varchar(255) DEFAULT NULL,
  `new_users_only` bit(1) NOT NULL,
  `start_at` datetime(6) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `total_usage_limit` int DEFAULT NULL,
  `usage_limit_per_user` int DEFAULT NULL,
  PRIMARY KEY (`promotion_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `provider_custom_field_submission` (
  `submission_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `assignment_id` bigint DEFAULT NULL,
  `field_id` bigint DEFAULT NULL,
  `provider_id` bigint DEFAULT NULL,
  `reusable_code` varchar(255) DEFAULT NULL,
  `reusable_field_type` varchar(255) DEFAULT NULL,
  `reuse_scope` varchar(255) DEFAULT NULL,
  `review_note` varchar(1000) DEFAULT NULL,
  `reviewed_at` datetime(6) DEFAULT NULL,
  `reviewed_by` bigint DEFAULT NULL,
  `service_provider_type_id` bigint DEFAULT NULL,
  `value_json` longtext NOT NULL,
  `verification_status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`submission_id`),
  UNIQUE KEY `uk_provider_assignment_custom_field` (`assignment_id`,`field_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `provider_education_qualification` (
  `education_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `assignment_id` bigint DEFAULT NULL,
  `completion_date` date DEFAULT NULL,
  `document_key` varchar(255) DEFAULT NULL,
  `field_of_study` varchar(255) DEFAULT NULL,
  `institute_name` varchar(255) DEFAULT NULL,
  `qualification_name` varchar(255) DEFAULT NULL,
  `rejection_reason` varchar(255) DEFAULT NULL,
  `result` varchar(255) DEFAULT NULL,
  `start_date` date DEFAULT NULL,
  `verification_status` varchar(255) DEFAULT NULL,
  `verified_at` datetime(6) DEFAULT NULL,
  `verified_by` bigint DEFAULT NULL,
  PRIMARY KEY (`education_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `provider_live_location` (
  `service_provider_id` bigint NOT NULL,
  `accuracy_meters` double DEFAULT NULL,
  `heading_degrees` double DEFAULT NULL,
  `latitude` decimal(9,6) NOT NULL,
  `longitude` decimal(9,6) NOT NULL,
  `received_at` datetime(6) NOT NULL,
  `recorded_at` datetime(6) NOT NULL,
  `speed_kmh` double DEFAULT NULL,
  PRIMARY KEY (`service_provider_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `provider_option_availability` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `available_date` date DEFAULT NULL,
  `day_of_week` enum('FRIDAY','MONDAY','SATURDAY','SUNDAY','THURSDAY','TUESDAY','WEDNESDAY') DEFAULT NULL,
  `end_time` time(6) DEFAULT NULL,
  `provider_option_id` bigint NOT NULL,
  `reason` varchar(500) DEFAULT NULL,
  `schedule_type` varchar(255) NOT NULL,
  `start_time` time(6) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_option_availability` (`provider_option_id`,`schedule_type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `provider_penalty` (
  `penalty_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `cancellation_id` bigint DEFAULT NULL,
  `collected_amount` decimal(38,2) NOT NULL,
  `collected_at` datetime(6) DEFAULT NULL,
  `collection_count` int NOT NULL,
  `currency_code` varchar(3) NOT NULL,
  `customer_paid_amount` decimal(38,2) NOT NULL,
  `customer_share_amount` decimal(38,2) NOT NULL,
  `customer_user_id` bigint NOT NULL,
  `funding_mode` varchar(30) DEFAULT NULL,
  `job_id` bigint NOT NULL,
  `last_operation_id` bigint DEFAULT NULL,
  `penalty_amount` decimal(38,2) NOT NULL,
  `penalty_fee` decimal(12,2) DEFAULT NULL,
  `penalty_percentage` decimal(5,2) DEFAULT NULL,
  `provider_user_id` bigint NOT NULL,
  `refund_policy_id` bigint DEFAULT NULL,
  `refund_policy_version` int DEFAULT NULL,
  `service_provider_id` bigint NOT NULL,
  `status` varchar(20) NOT NULL,
  `tier_name` varchar(100) DEFAULT NULL,
  `waive_reason` varchar(500) DEFAULT NULL,
  `waived_at` datetime(6) DEFAULT NULL,
  `waived_by_user_id` bigint DEFAULT NULL,
  PRIMARY KEY (`penalty_id`),
  UNIQUE KEY `uk_provider_penalty_job` (`job_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `provider_personal_address` (
  `service_provider_id` bigint NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `address_line1` varchar(255) NOT NULL,
  `address_line2` varchar(255) DEFAULT NULL,
  `city` varchar(100) NOT NULL,
  `country_code` varchar(2) DEFAULT NULL,
  `district` varchar(100) DEFAULT NULL,
  `latitude` decimal(9,6) DEFAULT NULL,
  `longitude` decimal(9,6) DEFAULT NULL,
  `postal_code` varchar(20) DEFAULT NULL,
  `province` varchar(100) DEFAULT NULL,
  PRIMARY KEY (`service_provider_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `provider_professional_certificate` (
  `certificate_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `assignment_id` bigint DEFAULT NULL,
  `certificate_number` varchar(255) DEFAULT NULL,
  `document_key` varchar(255) DEFAULT NULL,
  `expiry_date` date DEFAULT NULL,
  `issued_date` date DEFAULT NULL,
  `issuing_organization` varchar(255) DEFAULT NULL,
  `name` varchar(255) DEFAULT NULL,
  `rejection_reason` varchar(255) DEFAULT NULL,
  `verification_status` varchar(255) DEFAULT NULL,
  `verified_at` datetime(6) DEFAULT NULL,
  `verified_by` bigint DEFAULT NULL,
  PRIMARY KEY (`certificate_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `provider_service_language` (
  `provider_language_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `assignment_id` bigint DEFAULT NULL,
  `language_code` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`provider_language_id`),
  UNIQUE KEY `uk_provider_assignment_language` (`assignment_id`,`language_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `provider_service_option` (
  `provider_option_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `admin_status` varchar(255) DEFAULT NULL,
  `assignment_id` bigint DEFAULT NULL,
  `option_id` bigint DEFAULT NULL,
  `provider_id` bigint NOT NULL,
  `provider_status` varchar(255) DEFAULT NULL,
  `review_note` varchar(500) DEFAULT NULL,
  `reviewed_at` datetime(6) DEFAULT NULL,
  `reviewed_by` bigint DEFAULT NULL,
  `schedule_any_day` bit(1) DEFAULT NULL,
  `schedule_any_time` bit(1) DEFAULT NULL,
  `verification_status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`provider_option_id`),
  UNIQUE KEY `uk_provider_assignment_option` (`assignment_id`,`option_id`),
  UNIQUE KEY `uk_provider_shared_option` (`provider_id`,`option_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `provider_service_skill` (
  `provider_skill_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `assignment_id` bigint DEFAULT NULL,
  `rejection_reason` varchar(255) DEFAULT NULL,
  `skill_id` bigint DEFAULT NULL,
  `verification_status` varchar(255) DEFAULT NULL,
  `verified_at` datetime(6) DEFAULT NULL,
  `verified_by` bigint DEFAULT NULL,
  PRIMARY KEY (`provider_skill_id`),
  UNIQUE KEY `uk_provider_assignment_skill` (`assignment_id`,`skill_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `rating` (
  `rating_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `comment` text,
  `customer_id` bigint DEFAULT NULL,
  `job_id` bigint DEFAULT NULL,
  `moderated_by` bigint DEFAULT NULL,
  `moderation_reason` varchar(500) DEFAULT NULL,
  `rating` int DEFAULT NULL,
  `service_option_id` bigint DEFAULT NULL,
  `service_provider_id` bigint DEFAULT NULL,
  `service_type_id` bigint DEFAULT NULL,
  `status` varchar(20) DEFAULT NULL,
  PRIMARY KEY (`rating_id`),
  UNIQUE KEY `uk_rating_job_provider` (`job_id`,`service_provider_id`),
  KEY `idx_rating_provider_option` (`service_provider_id`,`service_option_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `referral` (
  `referral_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `qualified_at` datetime(6) DEFAULT NULL,
  `referral_code` varchar(255) DEFAULT NULL,
  `referral_program_id` bigint DEFAULT NULL,
  `referred_user_id` bigint DEFAULT NULL,
  `referrer_user_id` bigint DEFAULT NULL,
  `rewarded_at` datetime(6) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`referral_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `referral_code` (
  `referral_code_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `code` varchar(255) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  PRIMARY KEY (`referral_code_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `referral_program` (
  `referral_program_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `currency_code` varchar(255) DEFAULT NULL,
  `description` text,
  `end_at` datetime(6) DEFAULT NULL,
  `market_id` bigint DEFAULT NULL,
  `max_referrals_per_user` int DEFAULT NULL,
  `name` varchar(255) DEFAULT NULL,
  `referred_user_reward` decimal(38,2) DEFAULT NULL,
  `referrer_reward` decimal(38,2) DEFAULT NULL,
  `reward_trigger` varchar(255) DEFAULT NULL,
  `start_at` datetime(6) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `target_type` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`referral_program_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `referral_reward` (
  `referral_reward_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `amount` decimal(38,2) DEFAULT NULL,
  `referral_id` bigint DEFAULT NULL,
  `reward_type` varchar(255) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  `wallet_transaction_id` bigint DEFAULT NULL,
  PRIMARY KEY (`referral_reward_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `refund_policy` (
  `policy_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `currency_code` varchar(3) NOT NULL,
  `customer_no_show_refund_percentage` decimal(5,2) NOT NULL,
  `description` text,
  `effective_from` datetime(6) NOT NULL,
  `effective_to` datetime(6) DEFAULT NULL,
  `market_id` bigint NOT NULL,
  `name` varchar(150) NOT NULL,
  `no_provider_refund_percentage` decimal(5,2) NOT NULL,
  `offering_id` bigint DEFAULT NULL,
  `penalty_customer_share_percentage` decimal(5,2) DEFAULT NULL,
  `platform_fee_refundable` bit(1) NOT NULL,
  `processing_fee_refundable` bit(1) NOT NULL,
  `provider_cancellation_limit` int DEFAULT NULL,
  `provider_cancellation_refund_percentage` decimal(5,2) NOT NULL,
  `provider_cancellation_window_days` int DEFAULT NULL,
  `provider_no_show_refund_percentage` decimal(5,2) NOT NULL,
  `provider_penalty_grace_minutes` int DEFAULT NULL,
  `retained_provider_share_percentage` decimal(5,2) DEFAULT NULL,
  `service_failure_refund_percentage` decimal(5,2) NOT NULL,
  `status` varchar(20) NOT NULL,
  `version` int NOT NULL,
  PRIMARY KEY (`policy_id`),
  UNIQUE KEY `uk_refund_policy_market_version` (`market_id`,`version`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `refund_policy_tier` (
  `tier_id` bigint NOT NULL AUTO_INCREMENT,
  `cancellation_fee` decimal(12,2) NOT NULL,
  `minimum_minutes_before_start` int NOT NULL,
  `name` varchar(100) NOT NULL,
  `priority` int NOT NULL,
  `provider_penalty_fee` decimal(12,2) DEFAULT NULL,
  `provider_penalty_percentage` decimal(5,2) DEFAULT NULL,
  `refund_percentage` decimal(5,2) NOT NULL,
  `policy_id` bigint NOT NULL,
  PRIMARY KEY (`tier_id`),
  UNIQUE KEY `uk_refund_policy_tier_threshold` (`policy_id`,`minimum_minutes_before_start`),
  CONSTRAINT `FKrfw7tvs2rlegfe58gq90bbc2i` FOREIGN KEY (`policy_id`) REFERENCES `refund_policy` (`policy_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `role` (
  `role_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `description` varchar(255) DEFAULT NULL,
  `name` varchar(255) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`role_id`),
  UNIQUE KEY `uk_role_name` (`name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `role_permission` (
  `role_permission_id` bigint NOT NULL AUTO_INCREMENT,
  `permission_id` bigint DEFAULT NULL,
  `role_id` bigint DEFAULT NULL,
  PRIMARY KEY (`role_permission_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_custom_field` (
  `field_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `allowed_file_types_json` text,
  `code` varchar(255) DEFAULT NULL,
  `condition_json` text,
  `customer_visible` tinyint(1) NOT NULL DEFAULT '0',
  `default_value_json` text,
  `description` varchar(1000) DEFAULT NULL,
  `display_order` int DEFAULT NULL,
  `field_type` varchar(255) DEFAULT NULL,
  `filter_operator` varchar(255) DEFAULT NULL,
  `icon_json` text,
  `label` varchar(255) DEFAULT NULL,
  `maximum_file_size_mb` int DEFAULT NULL,
  `maximum_files` int DEFAULT NULL,
  `minimum_files` int DEFAULT NULL,
  `option_id` bigint DEFAULT NULL,
  `options_json` text,
  `profile_field` varchar(255) DEFAULT NULL,
  `required` bit(1) NOT NULL,
  `requires_approval` bit(1) NOT NULL,
  `reuse_scope` varchar(255) DEFAULT NULL,
  `scope` varchar(255) DEFAULT NULL,
  `searchable` tinyint(1) NOT NULL DEFAULT '0',
  `service_provider_type_id` bigint DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `value_source` varchar(255) DEFAULT NULL,
  `version` int DEFAULT NULL,
  PRIMARY KEY (`field_id`),
  UNIQUE KEY `uk_service_custom_field_code` (`service_provider_type_id`,`scope`,`option_id`,`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_custom_field_option` (
  `field_id` bigint NOT NULL,
  `option_id` bigint NOT NULL,
  PRIMARY KEY (`field_id`,`option_id`),
  CONSTRAINT `FKep4l5s70vyaoc9aog13unww5f` FOREIGN KEY (`field_id`) REFERENCES `service_custom_field` (`field_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_option` (
  `option_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `auto_cancel_after_minutes` int DEFAULT NULL,
  `booking_mode` varchar(255) DEFAULT NULL,
  `code` varchar(255) DEFAULT NULL,
  `default_capacity` int DEFAULT NULL,
  `description` varchar(1000) DEFAULT NULL,
  `display_order` int DEFAULT NULL,
  `fulfillment_model` varchar(255) DEFAULT NULL,
  `live_tracking_auto_start_minutes` int DEFAULT NULL,
  `live_tracking_mode` varchar(20) DEFAULT NULL,
  `location_enabled` bit(1) NOT NULL,
  `map_marker_field_id` bigint DEFAULT NULL,
  `minimum_notice_minutes` int DEFAULT NULL,
  `name` varchar(255) DEFAULT NULL,
  `no_show_claim_after_minutes` int DEFAULT NULL,
  `no_show_claim_deadline_hours` int DEFAULT NULL,
  `no_show_max_distance_meters` int DEFAULT NULL,
  `no_show_photo_max_age_minutes` int DEFAULT NULL,
  `platform_fee_percentage` decimal(5,2) DEFAULT NULL,
  `pricing_owner` varchar(20) NOT NULL,
  `provider_selection_mode` varchar(30) NOT NULL,
  `required_provider_count` int DEFAULT NULL,
  `route_average_speed_kmh` int DEFAULT NULL,
  `scheduling_model` varchar(255) DEFAULT NULL,
  `service_provider_type_id` bigint DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`option_id`),
  UNIQUE KEY `uk_service_option_code` (`service_provider_type_id`,`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_option_delivery_mode` (
  `option_id` bigint NOT NULL,
  `delivery_mode` varchar(40) NOT NULL,
  PRIMARY KEY (`option_id`,`delivery_mode`),
  CONSTRAINT `FKjhw0yf7bbwado5fc44eov29c2` FOREIGN KEY (`option_id`) REFERENCES `service_option` (`option_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_option_map_marker_condition` (
  `marker_rule_id` bigint NOT NULL,
  `choice_value` varchar(255) NOT NULL,
  `field_id` bigint NOT NULL,
  UNIQUE KEY `uk_marker_rule_field` (`marker_rule_id`,`field_id`),
  CONSTRAINT `FKqxc2pgcshchv5l6j17rubd5qc` FOREIGN KEY (`marker_rule_id`) REFERENCES `service_option_map_marker_rule` (`marker_rule_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_option_map_marker_rule` (
  `marker_rule_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `alt_text` varchar(300) DEFAULT NULL,
  `display_order` int NOT NULL,
  `media_type` varchar(20) NOT NULL,
  `object_key` varchar(1024) NOT NULL,
  `url` varchar(2048) NOT NULL,
  `option_id` bigint DEFAULT NULL,
  `service_provider_type_id` bigint DEFAULT NULL,
  `status` varchar(20) NOT NULL,
  PRIMARY KEY (`marker_rule_id`),
  KEY `idx_marker_rule_scope` (`service_provider_type_id`,`option_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_option_media` (
  `option_id` bigint NOT NULL,
  `alt_text` varchar(300) DEFAULT NULL,
  `display_order` int NOT NULL,
  `media_type` varchar(20) NOT NULL,
  `object_key` varchar(1024) NOT NULL,
  `url` varchar(2048) NOT NULL,
  KEY `FKgxh72meoxo6h7d7iy40421p1l` (`option_id`),
  CONSTRAINT `FKgxh72meoxo6h7d7iy40421p1l` FOREIGN KEY (`option_id`) REFERENCES `service_option` (`option_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_option_payment_method` (
  `option_id` bigint NOT NULL,
  `payment_method` varchar(30) NOT NULL,
  PRIMARY KEY (`option_id`,`payment_method`),
  CONSTRAINT `FK4i076tivmg4252cdqyhqbk9s4` FOREIGN KEY (`option_id`) REFERENCES `service_option` (`option_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_option_responsibility` (
  `option_id` bigint NOT NULL,
  `description` varchar(1000) DEFAULT NULL,
  `display_order` int NOT NULL,
  `is_required` bit(1) NOT NULL,
  `responsible_party` varchar(20) NOT NULL,
  `title` varchar(150) NOT NULL,
  KEY `FKr37c9vw03da3fr2cxgdekaw2k` (`option_id`),
  CONSTRAINT `FKr37c9vw03da3fr2cxgdekaw2k` FOREIGN KEY (`option_id`) REFERENCES `service_option` (`option_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_provider` (
  `service_provider_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `availability_status` varchar(255) DEFAULT NULL,
  `average_rating` decimal(38,2) DEFAULT NULL,
  `bio` text,
  `date_of_birth` date DEFAULT NULL,
  `first_name` varchar(255) DEFAULT NULL,
  `gender` varchar(255) DEFAULT NULL,
  `last_name` varchar(255) DEFAULT NULL,
  `nic_number` varchar(255) DEFAULT NULL,
  `passport_number` varchar(255) DEFAULT NULL,
  `profile_photo` varchar(255) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `total_ratings` int DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  `verification_status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`service_provider_id`),
  UNIQUE KEY `uk_service_provider_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_provider_availability` (
  `availability_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `all_day` bit(1) NOT NULL,
  `assignment_id` bigint DEFAULT NULL,
  `available_date` date DEFAULT NULL,
  `day_of_week` enum('FRIDAY','MONDAY','SATURDAY','SUNDAY','THURSDAY','TUESDAY','WEDNESDAY') DEFAULT NULL,
  `end_time` time(6) DEFAULT NULL,
  `reason` varchar(500) DEFAULT NULL,
  `schedule_type` varchar(255) DEFAULT NULL,
  `service_provider_id` bigint DEFAULT NULL,
  `start_time` time(6) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`availability_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_provider_bank_account` (
  `bank_account_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `account_holder_name` varchar(255) DEFAULT NULL,
  `account_number` varchar(255) DEFAULT NULL,
  `bank_name` varchar(255) DEFAULT NULL,
  `branch_name` varchar(255) DEFAULT NULL,
  `is_primary` bit(1) NOT NULL,
  `service_provider_id` bigint DEFAULT NULL,
  `verification_status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`bank_account_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_provider_document` (
  `document_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `document_name` varchar(255) DEFAULT NULL,
  `document_number` varchar(255) DEFAULT NULL,
  `document_type_id` bigint DEFAULT NULL,
  `document_url` varchar(255) DEFAULT NULL,
  `expiry_date` date DEFAULT NULL,
  `issued_date` date DEFAULT NULL,
  `parts_definition_json` longtext,
  `parts_json` longtext,
  `rejection_reason` varchar(255) DEFAULT NULL,
  `service_provider_id` bigint DEFAULT NULL,
  `verification_status` varchar(255) DEFAULT NULL,
  `verified_at` datetime(6) DEFAULT NULL,
  `verified_by` bigint DEFAULT NULL,
  PRIMARY KEY (`document_id`),
  UNIQUE KEY `uk_provider_document_type` (`service_provider_id`,`document_type_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_provider_market` (
  `provider_market_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `market_id` bigint DEFAULT NULL,
  `service_provider_id` bigint DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`provider_market_id`),
  UNIQUE KEY `uk_service_provider_market` (`service_provider_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_provider_payout` (
  `payout_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `amount` decimal(38,2) DEFAULT NULL,
  `bank_account_id` bigint DEFAULT NULL,
  `processed_at` datetime(6) DEFAULT NULL,
  `requested_at` datetime(6) DEFAULT NULL,
  `service_provider_id` bigint DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `transaction_reference` varchar(255) DEFAULT NULL,
  `wallet_id` bigint DEFAULT NULL,
  PRIMARY KEY (`payout_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_provider_service_area` (
  `service_area_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `assignment_id` bigint DEFAULT NULL,
  `capacity` int DEFAULT NULL,
  `city` varchar(255) DEFAULT NULL,
  `country` varchar(255) DEFAULT NULL,
  `delivery_mode` varchar(255) DEFAULT NULL,
  `district` varchar(255) DEFAULT NULL,
  `latitude` decimal(38,2) DEFAULT NULL,
  `location_name` varchar(255) DEFAULT NULL,
  `longitude` decimal(38,2) DEFAULT NULL,
  `market_id` bigint DEFAULT NULL,
  `option_id` bigint DEFAULT NULL,
  `province` varchar(255) DEFAULT NULL,
  `radius_km` decimal(38,2) DEFAULT NULL,
  `service_provider_id` bigint DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`service_area_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_provider_type` (
  `service_provider_type_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `availability_enabled` bit(1) NOT NULL,
  `certificate_requirement` varchar(255) DEFAULT NULL,
  `certificate_requires_approval` bit(1) NOT NULL,
  `description` varchar(255) DEFAULT NULL,
  `education_requirement` varchar(255) DEFAULT NULL,
  `education_requires_approval` bit(1) NOT NULL,
  `icon_url` varchar(255) DEFAULT NULL,
  `maximum_option_selections` int DEFAULT NULL,
  `minimum_option_selections` int DEFAULT NULL,
  `name` varchar(255) DEFAULT NULL,
  `options_required` bit(1) NOT NULL,
  `platform_fee_percentage` decimal(5,2) DEFAULT NULL,
  `service_areas_enabled` bit(1) NOT NULL,
  `status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`service_provider_type_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_provider_type_assignment` (
  `assignment_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `admin_status` varchar(255) DEFAULT NULL,
  `available_any_day` bit(1) NOT NULL,
  `available_any_time` bit(1) NOT NULL,
  `emergency_override` bit(1) NOT NULL,
  `emergency_override_at` datetime(6) DEFAULT NULL,
  `emergency_override_by` bigint DEFAULT NULL,
  `emergency_override_expires_at` datetime(6) DEFAULT NULL,
  `emergency_override_reason` varchar(255) DEFAULT NULL,
  `experience_years` decimal(38,2) DEFAULT NULL,
  `provider_status` varchar(255) DEFAULT NULL,
  `service_provider_id` bigint DEFAULT NULL,
  `service_provider_type_id` bigint DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `verification_status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`assignment_id`),
  UNIQUE KEY `uk_provider_type_assignment` (`service_provider_id`,`service_provider_type_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_provider_verification` (
  `verification_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `expires_at` datetime(6) DEFAULT NULL,
  `notes` text,
  `service_provider_id` bigint DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `verification_type` varchar(255) DEFAULT NULL,
  `verified_at` datetime(6) DEFAULT NULL,
  `verified_by` bigint DEFAULT NULL,
  PRIMARY KEY (`verification_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_type_document_requirement` (
  `requirement_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `document_type_id` bigint DEFAULT NULL,
  `mandatory` bit(1) NOT NULL,
  `option_id` bigint DEFAULT NULL,
  `requires_approval` bit(1) NOT NULL,
  `service_provider_type_id` bigint DEFAULT NULL,
  PRIMARY KEY (`requirement_id`),
  UNIQUE KEY `uk_service_type_document_requirement` (`service_provider_type_id`,`document_type_id`,`option_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_type_media` (
  `service_provider_type_id` bigint NOT NULL,
  `alt_text` varchar(300) DEFAULT NULL,
  `display_order` int NOT NULL,
  `media_type` varchar(20) NOT NULL,
  `object_key` varchar(1024) NOT NULL,
  `url` varchar(2048) NOT NULL,
  KEY `FKajrr4n1uu7nhrq1ypj0ctrg20` (`service_provider_type_id`),
  CONSTRAINT `FKajrr4n1uu7nhrq1ypj0ctrg20` FOREIGN KEY (`service_provider_type_id`) REFERENCES `service_provider_type` (`service_provider_type_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_type_option` (
  `option_id` bigint NOT NULL,
  `display_order` int NOT NULL,
  `map_marker_field_id` bigint DEFAULT NULL,
  `service_provider_type_id` bigint NOT NULL,
  `status` varchar(20) NOT NULL,
  UNIQUE KEY `uk_service_type_option` (`service_provider_type_id`,`option_id`),
  KEY `FK1p0hmaxk578wmypn0nv0ai0an` (`option_id`),
  CONSTRAINT `FK1p0hmaxk578wmypn0nv0ai0an` FOREIGN KEY (`option_id`) REFERENCES `service_option` (`option_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_type_responsibility` (
  `service_provider_type_id` bigint NOT NULL,
  `description` varchar(1000) DEFAULT NULL,
  `display_order` int NOT NULL,
  `is_required` bit(1) NOT NULL,
  `responsible_party` varchar(20) NOT NULL,
  `title` varchar(150) NOT NULL,
  KEY `FKnkxc409hu2qj7x98bqhxwh1v4` (`service_provider_type_id`),
  CONSTRAINT `FKnkxc409hu2qj7x98bqhxwh1v4` FOREIGN KEY (`service_provider_type_id`) REFERENCES `service_provider_type` (`service_provider_type_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `service_type_skill` (
  `skill_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `mandatory` bit(1) NOT NULL,
  `name` varchar(255) DEFAULT NULL,
  `requires_approval` bit(1) NOT NULL,
  `service_provider_type_id` bigint DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`skill_id`),
  UNIQUE KEY `uk_service_type_skill_name` (`service_provider_type_id`,`name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sms_gateway_settings` (
  `settings_id` bigint NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `api_token` varchar(4096) NOT NULL,
  `enabled` bit(1) NOT NULL,
  `sender_id` varchar(11) NOT NULL,
  PRIMARY KEY (`settings_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `support_contact` (
  `contact_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `audience` varchar(20) NOT NULL,
  `availability_text` varchar(200) DEFAULT NULL,
  `channel` varchar(20) NOT NULL,
  `label` varchar(100) NOT NULL,
  `language` varchar(8) DEFAULT NULL,
  `market_id` bigint DEFAULT NULL,
  `sort_order` int NOT NULL,
  `status` varchar(20) NOT NULL,
  `contact_value` varchar(255) NOT NULL,
  PRIMARY KEY (`contact_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `support_ticket` (
  `ticket_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `audience` varchar(20) NOT NULL,
  `booking_id` bigint DEFAULT NULL,
  `category` varchar(30) NOT NULL,
  `closed_at` datetime(6) DEFAULT NULL,
  `idempotency_key` varchar(100) DEFAULT NULL,
  `last_message_at` datetime(6) NOT NULL,
  `last_message_by` varchar(10) NOT NULL,
  `market_id` bigint DEFAULT NULL,
  `resolved_at` datetime(6) DEFAULT NULL,
  `status` varchar(20) NOT NULL,
  `subject` varchar(150) NOT NULL,
  `unread_replies` int NOT NULL,
  `user_id` bigint NOT NULL,
  `version` bigint DEFAULT NULL,
  PRIMARY KEY (`ticket_id`),
  UNIQUE KEY `uk_support_ticket_idempotency` (`user_id`,`idempotency_key`),
  KEY `idx_support_ticket_user` (`user_id`,`ticket_id`),
  KEY `idx_support_ticket_status` (`status`,`last_message_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `support_ticket_message` (
  `message_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `author_type` varchar(10) NOT NULL,
  `author_user_id` bigint NOT NULL,
  `body` text NOT NULL,
  `ticket_id` bigint NOT NULL,
  PRIMARY KEY (`message_id`),
  KEY `idx_support_message_ticket` (`ticket_id`,`message_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user` (
  `user_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `email` varchar(255) DEFAULT NULL,
  `email_verified` bit(1) NOT NULL,
  `last_login_at` datetime(6) DEFAULT NULL,
  `password_changed_at` datetime(6) DEFAULT NULL,
  `password_hash` varchar(255) DEFAULT NULL,
  `phone_number` varchar(255) DEFAULT NULL,
  `phone_verified` bit(1) NOT NULL,
  `status` varchar(255) DEFAULT NULL,
  `username` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`user_id`),
  UNIQUE KEY `uk_user_username` (`username`),
  UNIQUE KEY `uk_user_email` (`email`),
  UNIQUE KEY `uk_user_phone` (`phone_number`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_acquisition` (
  `user_acquisition_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `campaign` varchar(255) DEFAULT NULL,
  `content` varchar(255) DEFAULT NULL,
  `landing_page` varchar(2048) DEFAULT NULL,
  `medium` varchar(255) DEFAULT NULL,
  `referral_code` varchar(255) DEFAULT NULL,
  `source` varchar(255) DEFAULT NULL,
  `term` varchar(255) DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  PRIMARY KEY (`user_acquisition_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_auth_provider` (
  `auth_provider_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `provider` varchar(255) DEFAULT NULL,
  `provider_email` varchar(255) DEFAULT NULL,
  `provider_user_id` varchar(255) DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  PRIMARY KEY (`auth_provider_id`),
  UNIQUE KEY `uk_auth_provider_user` (`provider`,`provider_user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_bonus` (
  `user_bonus_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `amount` decimal(38,2) DEFAULT NULL,
  `awarded_at` datetime(6) DEFAULT NULL,
  `bonus_campaign_id` bigint DEFAULT NULL,
  `expires_at` datetime(6) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `used_at` datetime(6) DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  `wallet_transaction_id` bigint DEFAULT NULL,
  PRIMARY KEY (`user_bonus_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_communication_preference` (
  `preference_id` bigint NOT NULL AUTO_INCREMENT,
  `marketing_email` bit(1) NOT NULL,
  `marketing_push` bit(1) NOT NULL,
  `marketing_sms` bit(1) NOT NULL,
  `transactional_email` bit(1) NOT NULL,
  `transactional_push` bit(1) NOT NULL,
  `transactional_sms` bit(1) NOT NULL,
  `updated_at` datetime(6) DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  PRIMARY KEY (`preference_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_device` (
  `device_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `device_name` varchar(255) DEFAULT NULL,
  `device_token` varchar(255) DEFAULT NULL,
  `last_active_at` datetime(6) DEFAULT NULL,
  `platform` varchar(255) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  PRIMARY KEY (`device_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_mfa` (
  `mfa_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `enabled` bit(1) NOT NULL,
  `method` varchar(255) DEFAULT NULL,
  `secret_encrypted` varbinary(255) DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  `verified_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`mfa_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_role` (
  `user_role_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `role_id` bigint DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  PRIMARY KEY (`user_role_id`),
  UNIQUE KEY `uk_user_role` (`user_id`,`role_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_session` (
  `session_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `device_id` bigint DEFAULT NULL,
  `expires_at` datetime(6) DEFAULT NULL,
  `ip_address` varchar(255) DEFAULT NULL,
  `last_used_at` datetime(6) DEFAULT NULL,
  `refresh_token_hash` varchar(255) DEFAULT NULL,
  `revoked_at` datetime(6) DEFAULT NULL,
  `user_agent` varchar(1024) DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  PRIMARY KEY (`session_id`),
  UNIQUE KEY `uk_user_session_refresh_hash` (`refresh_token_hash`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `verification_token` (
  `verification_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `attempt_count` int DEFAULT NULL,
  `destination` varchar(255) DEFAULT NULL,
  `expires_at` datetime(6) DEFAULT NULL,
  `token_hash` varchar(255) DEFAULT NULL,
  `type` varchar(255) DEFAULT NULL,
  `used_at` datetime(6) DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  PRIMARY KEY (`verification_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wallet` (
  `wallet_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `available_balance` decimal(19,4) DEFAULT NULL,
  `currency_code` varchar(255) DEFAULT NULL,
  `funding_mode` varchar(255) DEFAULT NULL,
  `pending_balance` decimal(19,4) DEFAULT NULL,
  `reserved_balance` decimal(19,4) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `user_id` bigint DEFAULT NULL,
  `version` bigint DEFAULT NULL,
  PRIMARY KEY (`wallet_id`),
  UNIQUE KEY `uk_wallet_user_currency` (`user_id`,`currency_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wallet_ledger_entry` (
  `wallet_ledger_entry_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `account_key` varchar(255) NOT NULL,
  `balance_after` decimal(19,4) DEFAULT NULL,
  `balance_before` decimal(19,4) DEFAULT NULL,
  `bucket` varchar(255) NOT NULL,
  `currency_code` varchar(255) DEFAULT NULL,
  `delta` decimal(19,4) NOT NULL,
  `operation_id` bigint NOT NULL,
  `wallet_id` bigint DEFAULT NULL,
  PRIMARY KEY (`wallet_ledger_entry_id`),
  KEY `idx_wallet_ledger_history` (`wallet_id`,`wallet_ledger_entry_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wallet_operation` (
  `operation_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `actor_user_id` bigint DEFAULT NULL,
  `amount` decimal(19,4) DEFAULT NULL,
  `currency_code` varchar(255) DEFAULT NULL,
  `funding_mode` varchar(255) DEFAULT NULL,
  `job_id` bigint DEFAULT NULL,
  `operation_key` varchar(160) NOT NULL,
  `owner_user_id` bigint DEFAULT NULL,
  `payment_reference` varchar(100) DEFAULT NULL,
  `platform_fee` decimal(19,4) DEFAULT NULL,
  `platform_fee_percentage` decimal(5,2) DEFAULT NULL,
  `provider_earnings` decimal(19,4) DEFAULT NULL,
  `status` varchar(255) DEFAULT NULL,
  `type` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`operation_id`),
  UNIQUE KEY `UKjquwofn4pdbiqtr3mfjex3xyl` (`operation_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `wallet_transaction` (
  `wallet_transaction_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `amount` decimal(38,2) DEFAULT NULL,
  `balance_after` decimal(38,2) DEFAULT NULL,
  `balance_before` decimal(38,2) DEFAULT NULL,
  `description` varchar(255) DEFAULT NULL,
  `direction` varchar(255) DEFAULT NULL,
  `job_id` bigint DEFAULT NULL,
  `reference_id` bigint DEFAULT NULL,
  `reference_type` varchar(255) DEFAULT NULL,
  `transaction_type` varchar(255) DEFAULT NULL,
  `wallet_id` bigint DEFAULT NULL,
  PRIMARY KEY (`wallet_transaction_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40103 SET TIME_ZONE=@OLD_TIME_ZONE */;

/*!40101 SET SQL_MODE=@OLD_SQL_MODE */;
/*!40014 SET FOREIGN_KEY_CHECKS=@OLD_FOREIGN_KEY_CHECKS */;
/*!40014 SET UNIQUE_CHECKS=@OLD_UNIQUE_CHECKS */;
/*!40101 SET CHARACTER_SET_CLIENT=@OLD_CHARACTER_SET_CLIENT */;
/*!40101 SET CHARACTER_SET_RESULTS=@OLD_CHARACTER_SET_RESULTS */;
/*!40101 SET COLLATION_CONNECTION=@OLD_COLLATION_CONNECTION */;
/*!40111 SET SQL_NOTES=@OLD_SQL_NOTES */;


CREATE TABLE bthere_schema_history (
    version VARCHAR(16) NOT NULL PRIMARY KEY,
    description VARCHAR(160) NOT NULL,
    installed_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB;
INSERT INTO bthere_schema_history (version, description)
VALUES ('001', 'Initial empty staging schema');