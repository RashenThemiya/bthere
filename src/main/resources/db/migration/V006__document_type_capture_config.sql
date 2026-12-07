-- Presentation-only metadata for the provider app's document camera/crop guide.
-- code: stable identifier, the same on every server. capture_config_json: DocumentCaptureConfig JSON.
-- Both nullable: existing types keep working (clients fall back to free crop).
ALTER TABLE document_type
    ADD COLUMN code VARCHAR(50) NULL,
    ADD COLUMN capture_config_json TEXT NULL;
CREATE UNIQUE INDEX uk_document_type_code ON document_type (code);
