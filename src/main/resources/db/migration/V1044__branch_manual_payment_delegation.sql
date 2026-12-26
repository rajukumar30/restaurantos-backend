ALTER TABLE branch_users ADD COLUMN can_record_manual_payment BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE table_bill_payments ADD COLUMN recorded_by UUID REFERENCES app_users(id);

CREATE TABLE branch_manual_payment_access_audit (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    tenant_user_id UUID NOT NULL,
    changed_by UUID NOT NULL REFERENCES app_users(id),
    enabled BOOLEAN NOT NULL,
    changed_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    FOREIGN KEY (tenant_id, branch_id, tenant_user_id)
        REFERENCES branch_users(tenant_id, branch_id, tenant_user_id)
);
