ALTER TABLE platform_subscription_plans
    ADD COLUMN staff_seat_limit INTEGER CHECK (staff_seat_limit >= 0),
    ADD COLUMN branch_limit INTEGER CHECK (branch_limit >= 1);
