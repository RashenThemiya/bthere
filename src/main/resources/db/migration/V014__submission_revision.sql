-- Optimistic concurrency for provider requirement submissions (ETag / If-Match on
-- /providers/me/services/{assignmentId}/submissions). Existing rows start at revision 0.
ALTER TABLE service_provider_type_assignment
    ADD COLUMN submission_revision bigint NOT NULL DEFAULT 0;
