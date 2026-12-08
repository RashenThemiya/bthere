-- A withdrawal paid by manual bank transfer. One row per WITHDRAWAL gateway_intent (same id, provider
-- MANUAL_PAYOUT). The amount is held in the wallet until a finance admin marks it PAID (with the bank
-- reference) or REJECTED (with a reason, and the amount goes back to the wallet).
CREATE TABLE wallet_withdrawal (
    intent_id bigint NOT NULL,
    user_id bigint NOT NULL,
    account_type varchar(16) NOT NULL,
    funding_mode varchar(32) NOT NULL,
    status varchar(16) NOT NULL,
    bank_reference varchar(100) NULL,
    rejection_reason varchar(500) NULL,
    processed_by_user_id bigint NULL,
    processed_at datetime(6) NULL,
    created_at datetime(6) NOT NULL,
    PRIMARY KEY (intent_id),
    INDEX idx_wallet_withdrawal_status (status, intent_id),
    INDEX idx_wallet_withdrawal_user (user_id, intent_id)
);
