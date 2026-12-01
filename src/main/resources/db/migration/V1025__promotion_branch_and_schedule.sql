ALTER TABLE restaurant_promotions
 ADD COLUMN branch_id uuid,
 ADD COLUMN weekday_mask integer NOT NULL DEFAULT 127 CHECK (weekday_mask BETWEEN 1 AND 127),
 ADD COLUMN local_start time,
 ADD COLUMN local_end time,
 ADD CONSTRAINT promotion_branch_fk FOREIGN KEY (tenant_id, branch_id) REFERENCES branches(tenant_id,id),
 ADD CONSTRAINT promotion_hours CHECK ((local_start IS NULL AND local_end IS NULL) OR
     (local_start IS NOT NULL AND local_end IS NOT NULL AND local_start < local_end));

-- Monday is bit zero. Hours use the serving branch's wall clock, including DST.
CREATE FUNCTION promotion_window_open(mask integer, opens time, closes time, local_now timestamp)
RETURNS boolean LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $$
 SELECT (mask & (1 << (extract(isodow from local_now)::integer - 1))) <> 0
    AND (opens IS NULL OR (local_now::time >= opens AND local_now::time < closes))
$$;
CREATE INDEX idx_promotion_ledger_summary ON checkout_promotion_redemptions(tenant_id,promotion_id,status);

ALTER TABLE table_visits
 ADD COLUMN coupon_revision bigint NOT NULL DEFAULT 0,
 ADD COLUMN selected_coupon varchar(40),
 ADD COLUMN coupon_session_id uuid REFERENCES dining_sessions(id),
 ADD CONSTRAINT selected_coupon_session CHECK(selected_coupon IS NULL OR coupon_session_id IS NOT NULL);
