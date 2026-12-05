ALTER TABLE branch_checkout_settings ADD COLUMN pay_before_preparation BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE restaurant_orders DROP CONSTRAINT restaurant_orders_status_check;
ALTER TABLE restaurant_orders ADD CONSTRAINT restaurant_orders_status_check
    CHECK (status IN ('AWAITING_PAYMENT', 'NEW', 'ACCEPTED', 'PREPARING', 'READY', 'SERVED', 'CANCELLED'));

ALTER TABLE table_bill_payments ADD COLUMN prepaid_order_id UUID;
ALTER TABLE table_bill_payments ADD CONSTRAINT fk_table_bill_prepaid_order
    FOREIGN KEY (tenant_id, prepaid_order_id) REFERENCES restaurant_orders(tenant_id, id);
CREATE UNIQUE INDEX uq_table_bill_prepaid_order ON table_bill_payments(prepaid_order_id)
    WHERE prepaid_order_id IS NOT NULL AND status='PAID';
