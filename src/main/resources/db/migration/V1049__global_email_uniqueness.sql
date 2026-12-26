-- OR-58: Do not merge or delete identities. Resolve pre-existing duplicates explicitly.
-- Preflight: SELECT lower(btrim(email)), count(*) FROM app_users GROUP BY 1 HAVING count(*) > 1;
CREATE UNIQUE INDEX uq_app_users_normalized_email ON app_users (lower(btrim(email)));
