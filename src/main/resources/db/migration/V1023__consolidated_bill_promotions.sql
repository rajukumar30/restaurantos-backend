ALTER TABLE restaurant_orders ADD COLUMN checkout_discount numeric(12,2) NOT NULL DEFAULT 0 CHECK(checkout_discount>=0);
CREATE TABLE checkout_promotion_redemptions (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
 tenant_id uuid NOT NULL REFERENCES tenants(id),
 branch_id uuid NOT NULL REFERENCES branches(id),
 visit_id uuid NOT NULL REFERENCES table_visits(id),
 promotion_id uuid NOT NULL REFERENCES restaurant_promotions(id),
 code varchar(40) NOT NULL,
 subtotal numeric(12,2) NOT NULL CHECK(subtotal>0),
 discount numeric(12,2) NOT NULL CHECK(discount>0 AND discount<subtotal),
 status varchar(12) NOT NULL CHECK(status IN ('RESERVED','REDEEMED','RELEASED')),
 actor_id uuid NOT NULL REFERENCES app_users(id),
 created_at timestamptz NOT NULL DEFAULT now(),
 resolved_at timestamptz
);
CREATE UNIQUE INDEX uq_checkout_promotion_active ON checkout_promotion_redemptions(tenant_id,visit_id) WHERE status IN ('RESERVED','REDEEMED');
