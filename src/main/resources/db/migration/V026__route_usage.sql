-- Google Routes API call accounting. Holds counters and timestamps only: route content is never stored.
CREATE TABLE route_monthly_usage (
    usage_month CHAR(7) NOT NULL PRIMARY KEY,          -- YYYY-MM, UTC
    calls INT NOT NULL DEFAULT 0
);

-- Per booking, provider and requesting side (PROVIDER | CUSTOMER): cooldown and per-booking cap.
CREATE TABLE route_request_usage (
    job_id BIGINT NOT NULL,
    service_provider_id BIGINT NOT NULL,
    requester VARCHAR(10) NOT NULL,
    last_requested_at DATETIME(6) NOT NULL,
    calls INT NOT NULL DEFAULT 0,
    PRIMARY KEY (job_id, service_provider_id, requester)
);
