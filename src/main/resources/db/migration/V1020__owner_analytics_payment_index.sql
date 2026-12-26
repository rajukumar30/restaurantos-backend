CREATE INDEX IF NOT EXISTS idx_order_payments_branch_date ON restaurant_order_payments(tenant_id,branch_id,created_at);
