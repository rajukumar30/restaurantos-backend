CREATE TABLE pickup_promotion_reservations (
    order_id UUID PRIMARY KEY REFERENCES pickup_orders(id),
    promotion_id UUID NOT NULL REFERENCES restaurant_promotions(id),
    code VARCHAR(40) NOT NULL,
    discount_paise BIGINT NOT NULL CHECK (discount_paise > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_pickup_promotions_usage ON pickup_promotion_reservations(promotion_id, order_id);
