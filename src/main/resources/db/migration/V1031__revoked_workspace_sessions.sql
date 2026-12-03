CREATE TABLE revoked_workspace_sessions (
    session_id UUID PRIMARY KEY,
    expires_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_revoked_workspace_sessions_expiry ON revoked_workspace_sessions(expires_at);
