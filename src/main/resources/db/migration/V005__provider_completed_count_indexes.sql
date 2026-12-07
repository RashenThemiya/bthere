-- Provider profile completedBookings and the provider bookings list look jobs up by provider.

CREATE INDEX idx_job_provider_status ON job (assigned_service_provider_id, job_status);
CREATE INDEX idx_job_provider_assignment_provider ON job_provider_assignment (service_provider_id);
