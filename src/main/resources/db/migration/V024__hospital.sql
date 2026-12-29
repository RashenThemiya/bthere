-- Hospital directory (table hospital_directory; a legacy unused "hospital" table may exist and is left alone) for booking fields with valueSource HOSPITAL_DIRECTORY (Hospital Caregiver). Additive only.
CREATE TABLE hospital_directory (
 hospital_id BIGINT NOT NULL AUTO_INCREMENT,
 market_id BIGINT NOT NULL,
 name VARCHAR(200) NOT NULL,
 district VARCHAR(60) NOT NULL,
 city VARCHAR(100) NULL,
 sector VARCHAR(20) NOT NULL,
 category VARCHAR(100) NULL,
 latitude DECIMAL(10,7) NOT NULL,
 longitude DECIMAL(10,7) NOT NULL,
 status VARCHAR(20) NOT NULL,
 source_ref VARCHAR(100) NULL,
 created_at DATETIME(6) NOT NULL,
 updated_at DATETIME(6) NULL,
 PRIMARY KEY (hospital_id),
 CONSTRAINT uk_hospital_dir_market_district_name UNIQUE (market_id, district, name),
 CONSTRAINT uk_hospital_dir_market_source UNIQUE (market_id, source_ref),
 INDEX idx_hospital_dir_market_status_district (market_id, status, district)
);
