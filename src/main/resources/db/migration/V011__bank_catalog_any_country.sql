-- Bank catalog for any country:
-- * bank and branch codes up to 20 characters (India IFSC is 11, US routing numbers 9);
-- * optional SWIFT/BIC (8 or 11 characters) on the bank and on each branch.
ALTER TABLE bank
    MODIFY COLUMN code varchar(20) NOT NULL,
    ADD COLUMN swift_code varchar(11) NULL;
ALTER TABLE bank_branch
    MODIFY COLUMN code varchar(20) NOT NULL,
    ADD COLUMN swift_code varchar(11) NULL;
