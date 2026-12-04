CREATE TABLE onboarding_settings (
 id integer PRIMARY KEY CHECK(id=1),
 accepting_applications boolean NOT NULL DEFAULT true,
 max_active_restaurants integer NOT NULL DEFAULT 5 CHECK(max_active_restaurants BETWEEN 1 AND 50)
);
INSERT INTO onboarding_settings(id) VALUES(1);
CREATE TABLE onboarding_applications (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
 restaurant_name varchar(150) NOT NULL,
 owner_name varchar(150) NOT NULL,
 email varchar(255) NOT NULL UNIQUE,
 phone varchar(20) NOT NULL,
 city varchar(100) NOT NULL,
 restaurant_type varchar(40) NOT NULL,
 branches integer NOT NULL CHECK(branches BETWEEN 1 AND 100),
 plan_id uuid NOT NULL REFERENCES platform_subscription_plans(id),
 billing_cycle varchar(10) NOT NULL CHECK(billing_cycle IN ('MONTHLY','ANNUAL')),
 quoted_price_paise bigint NOT NULL CHECK(quoted_price_paise>=0),
 status varchar(16) NOT NULL DEFAULT 'PENDING' CHECK(status IN ('PENDING','INVITED','REJECTED','ONBOARDED')),
 invite_hash varchar(64) UNIQUE,
 invite_expires_at timestamptz,
 approved_by uuid REFERENCES app_users(id),
 trial_days integer CHECK(trial_days BETWEEN 1 AND 30),
 tenant_id uuid REFERENCES tenants(id),
 created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX idx_onboarding_status_created ON onboarding_applications(status,created_at DESC);
CREATE INDEX idx_onboarding_created ON onboarding_applications(created_at DESC);
