-- Proof of a payout bank account: the private storage key and type of the passbook first page or bank
-- statement the user uploaded. Finance cannot verify an account without it. Accounts added before this
-- change have no proof; already verified ones stay usable.
ALTER TABLE bank_account_detail
    ADD COLUMN proof_document_key varchar(255) NULL,
    ADD COLUMN proof_content_type varchar(50) NULL;
