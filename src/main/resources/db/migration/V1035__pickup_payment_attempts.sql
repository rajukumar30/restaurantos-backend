ALTER TABLE pickup_orders
    ADD COLUMN currency VARCHAR(3) NOT NULL DEFAULT 'INR' CHECK (currency = 'INR'),
    ADD UNIQUE (id, amount_paise, currency);

CREATE TABLE pickup_payment_attempts (
    order_id UUID PRIMARY KEY,
    amount_paise BIGINT NOT NULL,
    currency VARCHAR(3) NOT NULL,
    submitted_at TIMESTAMPTZ,
    gateway_order_id TEXT UNIQUE,
    CHECK (gateway_order_id IS NULL OR submitted_at IS NOT NULL),
    FOREIGN KEY (order_id, amount_paise, currency) REFERENCES pickup_orders(id, amount_paise, currency)
);

INSERT INTO pickup_payment_attempts(order_id, amount_paise, currency, submitted_at, gateway_order_id)
SELECT id, amount_paise, currency,
    CASE WHEN gateway_order_id IS NOT NULL THEN created_at END, gateway_order_id
FROM pickup_orders;
