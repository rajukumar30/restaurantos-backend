-- Existing unexposed transfer codes expire quickly; grants lacking source metadata cannot mint sessions.
ALTER TABLE workspace_transfer_codes
    ADD COLUMN source_expires_at TIMESTAMPTZ,
    ADD COLUMN source_mfa VARCHAR(128);
