CREATE TABLE mobile_refresh_sessions (
 id UUID PRIMARY KEY,
 user_id UUID NOT NULL REFERENCES app_users(id) ON DELETE CASCADE,
 tenant_id UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
 tenant_label VARCHAR(63) NOT NULL,
 password_digest CHAR(64) NOT NULL,
 current_hash CHAR(64) NOT NULL UNIQUE,
 previous_hash CHAR(64) UNIQUE,
 last_request_id CHAR(32),
 idle_expires_at TIMESTAMPTZ NOT NULL,
 absolute_expires_at TIMESTAMPTZ NOT NULL,
 CHECK (idle_expires_at <= absolute_expires_at)
);
CREATE INDEX mobile_refresh_expiry_idx ON mobile_refresh_sessions(absolute_expires_at);
CREATE INDEX mobile_refresh_idle_idx ON mobile_refresh_sessions(idle_expires_at);
