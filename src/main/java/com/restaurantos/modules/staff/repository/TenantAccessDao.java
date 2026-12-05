package com.restaurantos.modules.staff.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.util.UUID;

@Repository
public class TenantAccessDao {
    private final JdbcTemplate jdbc;
    public TenantAccessDao(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public boolean hasPermission(UUID userId, UUID tenantId, UUID branchId, String permission) {
        Boolean found = jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1
            FROM tenant_users tu
            JOIN app_users u ON u.id=tu.user_id AND u.status='ACTIVE'
            JOIN user_roles ur ON ur.tenant_id=tu.tenant_id AND ur.tenant_user_id=tu.id
            JOIN role_permissions rp ON rp.role_id=ur.role_id
            JOIN permissions p ON p.id=rp.permission_id
            JOIN tenants t ON t.id=tu.tenant_id
            WHERE tu.tenant_id=? AND tu.user_id=? AND tu.status='ACTIVE'
              AND t.status='ACTIVE' AND p.permission_key=?
              AND ((CAST(? AS UUID) IS NULL AND ur.branch_id IS NULL)
                OR EXISTS (SELECT 1 FROM branches b
                    WHERE b.tenant_id=tu.tenant_id AND b.id=? AND b.status='ACTIVE'
                      AND (ur.branch_id IS NULL OR EXISTS (SELECT 1 FROM branch_users bu
                            WHERE bu.tenant_id=tu.tenant_id AND bu.tenant_user_id=tu.id
                              AND bu.branch_id=b.id AND bu.branch_id=ur.branch_id AND bu.status='ACTIVE')))))
            """, Boolean.class, tenantId, userId, permission, branchId, branchId);
        return Boolean.TRUE.equals(found);
    }
    public boolean hasTenantWidePermission(UUID userId, UUID tenantId, String permission) {
        Boolean found = jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1
            FROM tenant_users tu
            JOIN app_users u ON u.id=tu.user_id AND u.status='ACTIVE'
            JOIN user_roles ur ON ur.tenant_id=tu.tenant_id AND ur.tenant_user_id=tu.id
            JOIN role_permissions rp ON rp.role_id=ur.role_id
            JOIN permissions p ON p.id=rp.permission_id
            JOIN tenants t ON t.id=tu.tenant_id
            WHERE tu.tenant_id=? AND tu.user_id=? AND tu.status='ACTIVE'
              AND t.status='ACTIVE' AND ur.branch_id IS NULL AND p.permission_key=?)
            """, Boolean.class, tenantId, userId, permission);
        return Boolean.TRUE.equals(found);
    }
    public boolean activeBranchExists(UUID tenantId, UUID branchId) {
        Boolean found = jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM branches b JOIN tenants t ON t.id=b.tenant_id WHERE b.tenant_id=? AND b.id=? AND b.status='ACTIVE' AND t.status='ACTIVE')
            """, Boolean.class, tenantId, branchId);
        return Boolean.TRUE.equals(found);
    }

    public boolean canRecordManualPayment(UUID user, UUID tenant, UUID branch) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS (
                SELECT 1 FROM branch_users bu
                JOIN tenant_users tu ON tu.tenant_id=bu.tenant_id AND tu.id=bu.tenant_user_id
                JOIN app_users u ON u.id=tu.user_id AND u.status='ACTIVE'
                JOIN branches b ON b.tenant_id=bu.tenant_id AND b.id=bu.branch_id AND b.status='ACTIVE'
                JOIN tenants t ON t.id=tu.tenant_id AND t.status='ACTIVE' AND t.service_type='TABLE_SERVICE'
                JOIN user_roles ur ON ur.tenant_id=bu.tenant_id AND ur.tenant_user_id=bu.tenant_user_id AND ur.branch_id=bu.branch_id
                JOIN roles r ON r.id=ur.role_id AND r.tenant_id=ur.tenant_id
                WHERE tu.user_id=? AND bu.tenant_id=? AND bu.branch_id=?
                  AND tu.status='ACTIVE' AND bu.status='ACTIVE' AND bu.can_record_manual_payment
                  AND r.role_key IN ('WAITER','STAFF')
            )
            """, Boolean.class, user, tenant, branch));
    }
}
