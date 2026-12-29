-- GST details are versioned: saving them again adds a row, so an old bill keeps the details it was issued with.
CREATE TABLE gst_profiles (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    scheme VARCHAR(12) NOT NULL CHECK (scheme IN ('REGULAR','COMPOSITION')),
    gstin CHAR(15) NOT NULL,
    legal_name VARCHAR(150) NOT NULL,
    address VARCHAR(300) NOT NULL,
    rate NUMERIC(4,2) NOT NULL CHECK (rate BETWEEN 0 AND 40),
    prices_include_tax BOOLEAN NOT NULL,
    invoice_prefix VARCHAR(4) NOT NULL CHECK (invoice_prefix ~ '^[A-Z0-9]{1,4}$'),
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_by UUID NOT NULL REFERENCES app_users(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CHECK ((scheme='COMPOSITION') = (rate=0)),
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branches(tenant_id, id)
);
CREATE UNIQUE INDEX uq_gst_profile_active ON gst_profiles(branch_id) WHERE active;

-- Chosen when the first order of a visit is placed. NULL means no GST on this visit.
ALTER TABLE table_visits ADD COLUMN gst_profile_id UUID REFERENCES gst_profiles(id);
-- GST added on top of the order; included in total_amount. NULL means none has been added.
ALTER TABLE restaurant_orders ADD COLUMN gst_tax NUMERIC(12,2) CHECK (gst_tax >= 0);
ALTER TABLE pickup_orders ADD COLUMN gst_profile_id UUID REFERENCES gst_profiles(id),
    ADD COLUMN gst_paise BIGINT NOT NULL DEFAULT 0 CHECK (gst_paise >= 0);

CREATE TABLE gst_invoice_series (
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    gstin CHAR(15) NOT NULL,
    financial_year CHAR(4) NOT NULL,
    prefix VARCHAR(4) NOT NULL,
    last_number INTEGER NOT NULL CHECK (last_number BETWEEN 1 AND 999999),
    PRIMARY KEY (tenant_id, gstin, financial_year, prefix)
);

CREATE TABLE gst_invoices (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    profile_id UUID NOT NULL REFERENCES gst_profiles(id),
    visit_id UUID UNIQUE REFERENCES table_visits(id),
    pickup_order_id UUID UNIQUE REFERENCES pickup_orders(id),
    gstin CHAR(15) NOT NULL,
    invoice_number VARCHAR(16) NOT NULL,
    issued_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    taxable_paise BIGINT NOT NULL CHECK (taxable_paise >= 0),
    cgst_paise BIGINT NOT NULL CHECK (cgst_paise >= 0),
    sgst_paise BIGINT NOT NULL CHECK (sgst_paise >= 0),
    total_paise BIGINT NOT NULL CHECK (total_paise > 0),
    CHECK (num_nonnulls(visit_id, pickup_order_id)=1),
    CHECK (total_paise = taxable_paise + cgst_paise + sgst_paise),
    UNIQUE (tenant_id, gstin, invoice_number),
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branches(tenant_id, id)
);
CREATE INDEX idx_gst_invoices_register ON gst_invoices(tenant_id, branch_id, issued_at);
