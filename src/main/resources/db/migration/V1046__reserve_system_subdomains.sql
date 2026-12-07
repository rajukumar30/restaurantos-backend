-- OR-56: Preserve existing tenant URLs. Never silently rename a restaurant.
-- Before rollout inspect: SELECT id, name, subdomain FROM tenants WHERE subdomain IN ('www','admin','api','app','support','login','mail','status','docs','id','auth','assets','cdn');
-- Resolve any collisions with the affected restaurant before applying this migration.
ALTER TABLE tenants ADD CONSTRAINT chk_tenants_subdomain_not_system
    CHECK (subdomain NOT IN ('www','admin','api','app','support','login','mail','status','docs','id','auth','assets','cdn'));
