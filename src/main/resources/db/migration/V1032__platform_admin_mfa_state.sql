CREATE TABLE platform_admin_mfa_state (
    user_id UUID NOT NULL REFERENCES app_users(id) ON DELETE CASCADE,
    enrollment_id CHAR(64) NOT NULL,
    last_step BIGINT NOT NULL DEFAULT -1,
    window_started_at TIMESTAMPTZ NOT NULL,
    attempts SMALLINT NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 5),
    PRIMARY KEY (user_id, enrollment_id)
);
