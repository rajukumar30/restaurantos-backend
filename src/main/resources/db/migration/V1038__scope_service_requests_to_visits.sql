ALTER TABLE service_requests ADD COLUMN visit_id UUID REFERENCES table_visits(id);

-- Carry over active requests only when they belong to the party still at the table.
UPDATE service_requests AS request
SET visit_id = visit.id
FROM table_visits AS visit
WHERE request.tenant_id = visit.tenant_id
  AND request.branch_id = visit.branch_id
  AND request.table_id = visit.table_id
  AND visit.status IN ('OPEN', 'PAYMENT_PENDING', 'PAID')
  AND request.status IN ('REQUESTED', 'ON_THE_WAY')
  AND request.created_at >= visit.opened_at;

UPDATE service_requests
SET status = 'CANCELLED', cancelled_at = NOW()
WHERE visit_id IS NULL AND status IN ('REQUESTED', 'ON_THE_WAY');

DROP INDEX uq_service_request_active_type;
CREATE UNIQUE INDEX uq_service_request_active_visit_type ON service_requests(visit_id, request_type)
WHERE status IN ('REQUESTED', 'ON_THE_WAY');
