ALTER TABLE restaurant_promotions ADD COLUMN title varchar(100);

CREATE TABLE promotion_audit (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 tenant_id uuid NOT NULL REFERENCES tenants(id),
 promotion_id uuid NOT NULL REFERENCES restaurant_promotions(id),
 actor_id uuid NOT NULL REFERENCES app_users(id),
 action varchar(10) NOT NULL CHECK(action IN ('CREATED','ENABLED','DISABLED')),
 created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX idx_promotion_audit_latest ON promotion_audit(tenant_id,promotion_id,id DESC);
