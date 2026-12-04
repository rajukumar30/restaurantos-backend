CREATE TABLE branch_refunds (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    payment_source VARCHAR(12) NOT NULL CHECK (payment_source IN ('TABLE','PICKUP','COUNTER')),
    payment_id UUID NOT NULL,
    channel VARCHAR(12) NOT NULL CHECK (channel IN ('CASH','ELECTRONIC')),
    amount_paise BIGINT NOT NULL CHECK (amount_paise > 0),
    reason VARCHAR(30) NOT NULL,
    status VARCHAR(12) NOT NULL CHECK (status IN ('REQUESTED','PROCESSING','COMPLETED','FAILED')),
    reference VARCHAR(120),
    requested_by UUID NOT NULL REFERENCES app_users(id),
    updated_by UUID NOT NULL REFERENCES app_users(id),
    requested_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    completed_at TIMESTAMPTZ,
    CHECK ((status='COMPLETED') = (completed_at IS NOT NULL)),
    CHECK (status NOT IN ('PROCESSING','COMPLETED') OR reference IS NOT NULL),
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branches(tenant_id, id)
);

CREATE INDEX branch_refunds_payment_idx ON branch_refunds(tenant_id, branch_id, payment_source, payment_id);
CREATE INDEX branch_refunds_shift_idx ON branch_refunds(tenant_id, branch_id, completed_at);
CREATE UNIQUE INDEX branch_refunds_reference_idx ON branch_refunds(tenant_id, branch_id, channel, reference)
    WHERE reference IS NOT NULL AND status <> 'FAILED';

CREATE TABLE branch_closeout_observations (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    starts_at TIMESTAMPTZ NOT NULL,
    ends_at TIMESTAMPTZ NOT NULL,
    electronic_paise BIGINT NOT NULL CHECK (electronic_paise >= 0),
    cash_paise BIGINT NOT NULL CHECK (cash_paise >= 0),
    electronic_refunds_paise BIGINT NOT NULL CHECK (electronic_refunds_paise >= 0),
    cash_refunds_paise BIGINT NOT NULL CHECK (cash_refunds_paise >= 0),
    reference VARCHAR(120) NOT NULL,
    recorded_by UUID NOT NULL REFERENCES app_users(id),
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CHECK (ends_at > starts_at),
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branches(tenant_id, id)
);
CREATE INDEX branch_closeout_shift_idx ON branch_closeout_observations
    (tenant_id, branch_id, starts_at, ends_at, recorded_at DESC);

CREATE INDEX table_bill_payments_closeout_idx ON table_bill_payments(tenant_id, confirmed_at, visit_id)
    WHERE status='PAID' AND currency='INR';
CREATE INDEX restaurant_order_payments_closeout_idx ON restaurant_order_payments(tenant_id, branch_id, created_at);
