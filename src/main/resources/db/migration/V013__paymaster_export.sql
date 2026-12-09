-- Paymaster: finance selects PROCESSING withdrawals and generates Commercial Bank One-To-Many upload files.
-- Withdrawal status: PROCESSING -> PAYMASTER_GENERATED -> PAYMENT_PROCESSING (file downloaded for upload) -> PAID.
-- A GENERATED file can be cancelled; its withdrawals go back to PROCESSING.
ALTER TABLE wallet_withdrawal
    MODIFY COLUMN status varchar(24) NOT NULL,
    ADD COLUMN paymaster_file_id bigint NULL,
    ADD INDEX idx_wallet_withdrawal_paymaster_file (paymaster_file_id);

CREATE TABLE paymaster_export (
    export_id bigint NOT NULL AUTO_INCREMENT,
    format_code varchar(40) NOT NULL,
    currency_code char(3) NOT NULL,
    max_file_amount decimal(19,2) NOT NULL,
    sender_description varchar(30) NOT NULL,
    beneficiary_description varchar(30) NOT NULL,
    purpose_code varchar(6) NOT NULL,
    purpose_description varchar(150) NOT NULL,
    total_amount decimal(19,2) NOT NULL,
    withdrawal_count int NOT NULL,
    file_count int NOT NULL,
    generated_by_user_id bigint NOT NULL,
    created_at datetime(6) NOT NULL,
    PRIMARY KEY (export_id)
);

CREATE TABLE paymaster_export_file (
    file_id bigint NOT NULL AUTO_INCREMENT,
    export_id bigint NOT NULL,
    file_sequence int NOT NULL,
    file_name varchar(120) NOT NULL,
    status varchar(24) NOT NULL,
    file_amount decimal(19,2) NOT NULL,
    withdrawal_count int NOT NULL,
    storage_key varchar(300) NOT NULL,
    sha256 char(64) NOT NULL,
    size_bytes bigint NOT NULL,
    download_count int NOT NULL,
    last_downloaded_by_user_id bigint NULL,
    last_downloaded_at datetime(6) NULL,
    processing_by_user_id bigint NULL,
    processing_at datetime(6) NULL,
    cancelled_by_user_id bigint NULL,
    cancelled_at datetime(6) NULL,
    created_at datetime(6) NOT NULL,
    PRIMARY KEY (file_id),
    UNIQUE KEY uk_paymaster_export_file_sequence (export_id, file_sequence),
    INDEX idx_paymaster_export_file_status (status, file_id),
    CONSTRAINT fk_paymaster_file_export FOREIGN KEY (export_id) REFERENCES paymaster_export (export_id)
);

-- One line of a file. The full account number is only in the stored file; here only the last 4 digits.
CREATE TABLE paymaster_export_item (
    item_id bigint NOT NULL AUTO_INCREMENT,
    file_id bigint NOT NULL,
    line_number int NOT NULL,
    withdrawal_id bigint NOT NULL,
    user_id bigint NOT NULL,
    transfer_type varchar(10) NOT NULL,
    amount decimal(19,2) NOT NULL,
    account_last4 varchar(4) NOT NULL,
    account_holder_name varchar(100) NOT NULL,
    bank_name varchar(100) NOT NULL,
    swift_code varchar(11) NULL,
    reference varchar(30) NOT NULL,
    PRIMARY KEY (item_id),
    UNIQUE KEY uk_paymaster_item_line (file_id, line_number),
    INDEX idx_paymaster_item_withdrawal (withdrawal_id),
    CONSTRAINT fk_paymaster_item_file FOREIGN KEY (file_id) REFERENCES paymaster_export_file (file_id)
);
