ALTER TABLE pickup_orders
    ADD COLUMN guest_contact_ciphertext TEXT,
    ADD CONSTRAINT pickup_contact_one_representation CHECK (
        guest_contact_ciphertext IS NULL OR (guest_name IS NULL AND guest_phone IS NULL)
    );

CREATE INDEX pickup_contact_backfill_idx ON pickup_orders (id)
    WHERE guest_contact_ciphertext IS NULL AND guest_name IS NOT NULL;

INSERT INTO permissions(permission_key, description)
VALUES ('pickup:contact:read', 'View contact details on pickup orders')
ON CONFLICT (permission_key) DO NOTHING;

INSERT INTO role_permissions(role_id, permission_id)
SELECT r.id, p.id
FROM roles r
CROSS JOIN permissions p
WHERE r.tenant_id IS NOT NULL AND r.role_key IN ('OWNER', 'RESTAURANT_OWNER', 'MANAGER')
    AND p.permission_key = 'pickup:contact:read'
ON CONFLICT DO NOTHING;

CREATE TABLE pickup_contact_access_audit (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    order_id UUID NOT NULL,
    actor_user_id UUID NOT NULL,
    accessed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branches(tenant_id, id)
);
