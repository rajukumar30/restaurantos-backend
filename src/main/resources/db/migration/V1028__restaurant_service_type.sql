ALTER TABLE tenants ADD COLUMN service_type VARCHAR(24) NOT NULL DEFAULT 'TABLE_SERVICE'
    CHECK (service_type IN ('TABLE_SERVICE', 'SELF_SERVICE_DINE_IN'));

CREATE INDEX table_visits_service_transition_idx ON table_visits(tenant_id)
    WHERE status IN ('OPEN','PAYMENT_PENDING');
CREATE INDEX pickup_orders_service_transition_idx ON pickup_orders(tenant_id);

-- Share the restaurant lock with any order writer. The mode switch takes an
-- exclusive lock before checking for work in progress.
CREATE FUNCTION enforce_restaurant_service_type() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE current_type TEXT;
BEGIN
    SELECT service_type INTO current_type FROM tenants WHERE id=NEW.tenant_id FOR SHARE;
    IF current_type <> TG_ARGV[0] THEN
        RAISE EXCEPTION 'Restaurant service type does not allow this order'
            USING ERRCODE = '23514', CONSTRAINT = 'restaurant_service_type_matches_order';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER table_visit_service_type BEFORE INSERT ON table_visits
    FOR EACH ROW EXECUTE FUNCTION enforce_restaurant_service_type('TABLE_SERVICE');
CREATE TRIGGER table_order_service_type BEFORE INSERT ON restaurant_orders
    FOR EACH ROW EXECUTE FUNCTION enforce_restaurant_service_type('TABLE_SERVICE');
CREATE TRIGGER self_service_order_type BEFORE INSERT ON pickup_orders
    FOR EACH ROW EXECUTE FUNCTION enforce_restaurant_service_type('SELF_SERVICE_DINE_IN');
