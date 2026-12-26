ALTER TABLE pickup_payment_attempts ADD COLUMN last_reconciled_at TIMESTAMPTZ;

CREATE TABLE pickup_capture_checks (
    branch_id UUID NOT NULL REFERENCES branches(id),
    gateway_payment_id VARCHAR(68) NOT NULL,
    gateway_order_id VARCHAR(70) NOT NULL,
    amount_paise BIGINT NOT NULL CHECK (amount_paise > 0),
    currency VARCHAR(3) NOT NULL,
    matched BOOLEAN NOT NULL,
    observed_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (branch_id, gateway_payment_id)
);

CREATE INDEX pickup_capture_checks_review_idx ON pickup_capture_checks(branch_id, observed_at DESC)
    WHERE NOT matched;
