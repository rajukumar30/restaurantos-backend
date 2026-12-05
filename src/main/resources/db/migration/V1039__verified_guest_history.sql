ALTER TABLE guest_otp_challenges ADD COLUMN provider_sid VARCHAR(34);
ALTER TABLE guest_customer_sessions ADD COLUMN provider_verified BOOLEAN NOT NULL DEFAULT FALSE;
CREATE INDEX idx_guest_otp_phone_limit ON guest_otp_challenges(phone,created_at DESC);

CREATE TABLE guest_history_accounts (
 id UUID PRIMARY KEY,
 tenant_id UUID NOT NULL REFERENCES tenants(id),
 phone_key CHAR(64) NOT NULL,
 UNIQUE (tenant_id, phone_key),
 UNIQUE (tenant_id, id)
);

ALTER TABLE pickup_orders ADD COLUMN history_account_id UUID;
ALTER TABLE pickup_orders ADD CONSTRAINT pickup_history_account_fk
  FOREIGN KEY (tenant_id, history_account_id) REFERENCES guest_history_accounts(tenant_id, id);
CREATE INDEX idx_pickup_guest_history ON pickup_orders(tenant_id, history_account_id, paid_at DESC)
 WHERE paid_at IS NOT NULL AND history_account_id IS NOT NULL;
