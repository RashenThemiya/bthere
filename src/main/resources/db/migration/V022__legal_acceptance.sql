-- Which published Privacy Policy / Terms version each user accepted. Additive only.
CREATE TABLE legal_acceptance (
 acceptance_id BIGINT NOT NULL AUTO_INCREMENT,
 user_id BIGINT NOT NULL,
 document_id BIGINT NOT NULL,
 type VARCHAR(30) NOT NULL,
 version VARCHAR(30) NOT NULL,
 audience VARCHAR(20) NOT NULL,
 ip_address VARCHAR(45) NULL,
 user_agent VARCHAR(255) NULL,
 created_at DATETIME(6) NOT NULL,
 PRIMARY KEY (acceptance_id),
 CONSTRAINT uk_legal_acceptance_user_document UNIQUE (user_id, document_id),
 INDEX idx_legal_acceptance_user (user_id)
);
