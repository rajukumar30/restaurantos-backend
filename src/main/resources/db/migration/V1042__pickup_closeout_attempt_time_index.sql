CREATE INDEX pickup_payment_attempts_submitted_idx ON pickup_payment_attempts (submitted_at)
    WHERE submitted_at IS NOT NULL;
