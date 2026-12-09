-- A user whose bank is not in the catalog types the bank (and optional branch / SWIFT) instead of choosing one.
-- bank_id is then NULL; finance checks the typed bank against the uploaded proof before verifying.
ALTER TABLE bank_account_detail
    MODIFY COLUMN bank_id bigint NULL,
    ADD COLUMN manual_bank_name varchar(100) NULL,
    ADD COLUMN manual_branch_name varchar(150) NULL,
    ADD COLUMN manual_swift_code varchar(11) NULL;
