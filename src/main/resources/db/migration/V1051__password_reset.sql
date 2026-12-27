-- Sessions issued before this instant were signed in with a password that has since been replaced.
ALTER TABLE app_users ADD COLUMN sessions_valid_from TIMESTAMPTZ;

-- Only digests of single-use reset links are stored. Each channel keeps its own link, so an
-- anonymous "forgot password" request cannot cancel a link issued by a platform administrator.
CREATE TABLE password_reset_tokens (
    token_hash CHAR(64) PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES app_users(id) ON DELETE CASCADE,
    channel VARCHAR(10) NOT NULL CHECK (channel IN ('EMAIL', 'ADMIN')),
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_password_reset_user_channel UNIQUE (user_id, channel),
    CONSTRAINT chk_password_reset_hash CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT chk_password_reset_expiry CHECK (expires_at > created_at)
);
