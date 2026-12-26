ALTER TABLE branches ADD COLUMN pickup_enabled BOOLEAN NOT NULL DEFAULT FALSE;

CREATE SEQUENCE pickup_number_seq;

CREATE TABLE pickup_orders (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    guest_token_hash CHAR(64) NOT NULL UNIQUE,
    cart_hash CHAR(64) NOT NULL,
    gateway_order_id TEXT UNIQUE,
    gateway_payment_id TEXT UNIQUE,
    merchant_key_id TEXT NOT NULL,
    amount_paise BIGINT NOT NULL CHECK (amount_paise > 0),
    pickup_number BIGINT UNIQUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    paid_at TIMESTAMPTZ,
    CHECK ((paid_at IS NULL AND pickup_number IS NULL AND gateway_payment_id IS NULL)
        OR (paid_at IS NOT NULL AND pickup_number IS NOT NULL AND gateway_payment_id IS NOT NULL)),
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branches(tenant_id, id)
);

CREATE TABLE pickup_items (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id UUID NOT NULL REFERENCES pickup_orders(id),
    menu_item_id UUID NOT NULL,
    name VARCHAR(150) NOT NULL,
    quantity INTEGER NOT NULL CHECK (quantity BETWEEN 1 AND 20),
    unit_price_paise BIGINT NOT NULL CHECK (unit_price_paise > 0),
    prep_minutes INTEGER NOT NULL CHECK (prep_minutes BETWEEN 1 AND 240),
    status VARCHAR(12) NOT NULL DEFAULT 'PREPARING'
        CHECK (status IN ('PREPARING', 'READY', 'COLLECTED')),
    UNIQUE(order_id, menu_item_id)
);

CREATE INDEX pickup_orders_queue_idx ON pickup_orders(tenant_id, branch_id, paid_at)
    WHERE paid_at IS NOT NULL;
