-- Genie Business customer per user and funding mode (GENIE or GENIE_SANDBOX). Saved cards live at Genie,
-- attached to this customer; this table stores no card data.
CREATE TABLE genie_customer (
    genie_customer_row_id bigint NOT NULL AUTO_INCREMENT,
    user_id bigint NOT NULL,
    mode varchar(16) NOT NULL,
    genie_customer_id varchar(64) NOT NULL,
    created_at datetime(6) NOT NULL,
    PRIMARY KEY (genie_customer_row_id),
    CONSTRAINT uk_genie_customer_user_mode UNIQUE (user_id, mode)
);
