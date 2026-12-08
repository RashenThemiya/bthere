-- Wallet top-ups paid on Genie: the Genie transaction behind an intent, its payment page and funding mode.
ALTER TABLE gateway_intent
    ADD COLUMN external_id varchar(64) NULL,
    ADD COLUMN checkout_url varchar(500) NULL,
    ADD COLUMN funding_mode varchar(32) NULL,
    ADD COLUMN expires_at datetime(6) NULL;
CREATE INDEX idx_gateway_intent_external ON gateway_intent (external_id);
CREATE INDEX idx_gateway_intent_provider_status ON gateway_intent (provider, status, expires_at);
