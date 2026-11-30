ALTER TABLE customer_feedback ADD COLUMN visit_id UUID REFERENCES table_visits(id);
CREATE UNIQUE INDEX uq_feedback_tenant_visit ON customer_feedback(tenant_id,visit_id);
