ALTER TABLE pickup_orders ADD UNIQUE (tenant_id,id);

ALTER TABLE bill_receipt_links
    ALTER COLUMN visit_id DROP NOT NULL,
    DROP CONSTRAINT uq_receipt_visit,
    ADD COLUMN pickup_order_id UUID,
    ADD CONSTRAINT receipt_one_order_scope CHECK (num_nonnulls(visit_id,pickup_order_id)=1),
    ADD CONSTRAINT receipt_pickup_tenant_fk
        FOREIGN KEY (tenant_id,pickup_order_id) REFERENCES pickup_orders(tenant_id,id);
CREATE INDEX idx_receipt_visit_scope ON bill_receipt_links(visit_id,expires_at) WHERE visit_id IS NOT NULL;
CREATE INDEX idx_receipt_pickup_scope ON bill_receipt_links(pickup_order_id,expires_at)
    WHERE pickup_order_id IS NOT NULL;

ALTER TABLE customer_feedback
    ADD COLUMN pickup_order_id UUID,
    ADD CONSTRAINT feedback_pickup_tenant_fk
        FOREIGN KEY (tenant_id,pickup_order_id) REFERENCES pickup_orders(tenant_id,id),
    ADD CONSTRAINT feedback_one_visit_or_pickup CHECK (num_nonnulls(visit_id,pickup_order_id)<=1);
CREATE UNIQUE INDEX uq_feedback_tenant_pickup ON customer_feedback(tenant_id,pickup_order_id);
