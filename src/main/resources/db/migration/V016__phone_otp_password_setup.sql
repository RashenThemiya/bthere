-- Old sessions deliberately have no phone possession proof; users must perform a fresh OTP login.
ALTER TABLE user_session ADD COLUMN phone_otp_verified_at DATETIME(6) NULL;
ALTER TABLE user_session ADD COLUMN phone_otp_verified_number VARCHAR(16) NULL;
ALTER TABLE user_session ADD COLUMN phone_otp_setup_authorized_at DATETIME(6) NULL;
ALTER TABLE `user` ADD COLUMN provider_onboarding_required BOOLEAN NOT NULL DEFAULT FALSE;
CREATE TABLE authentication_throttle (
    throttle_key VARCHAR(64) PRIMARY KEY,
    attempts INT NOT NULL DEFAULT 0,
    window_started_at DATETIME(6) NULL
);
CREATE INDEX ix_verification_authorization ON verification_token (type,token_hash);
