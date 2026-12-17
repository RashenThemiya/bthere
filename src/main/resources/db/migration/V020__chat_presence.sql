-- Chat participant presence: one row per user and app, refreshed by foreground heartbeats.
CREATE TABLE chat_presence (
 user_id BIGINT NOT NULL,
 app VARCHAR(20) NOT NULL,
 state VARCHAR(10) NOT NULL,
 last_seen_at DATETIME(6) NOT NULL,
 PRIMARY KEY (user_id, app)
);
