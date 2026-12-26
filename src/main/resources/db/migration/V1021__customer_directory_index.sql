CREATE INDEX IF NOT EXISTS idx_orders_customer_directory ON restaurant_orders(tenant_id,created_at DESC) WHERE customer_phone IS NOT NULL AND status<>'CANCELLED';
