-- OR-57: Store only digests of short-lived, browser-bound authorization codes.
CREATE TABLE workspace_transfer_codes (
    code_hash CHAR(64) PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES app_users(id) ON DELETE CASCADE,
    source_session_id UUID NOT NULL,
    tenant_id UUID REFERENCES tenants(id) ON DELETE CASCADE,
    destination_origin VARCHAR(300) NOT NULL,
    proof_challenge VARCHAR(43) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT chk_workspace_transfer_code_hash CHECK (code_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT chk_workspace_transfer_challenge CHECK (proof_challenge ~ '^[A-Za-z0-9_-]{43}$')
);
CREATE INDEX idx_workspace_transfer_codes_expiry ON workspace_transfer_codes(expires_at);
