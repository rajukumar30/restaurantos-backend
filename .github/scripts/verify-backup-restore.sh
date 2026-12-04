#!/usr/bin/env bash
set -euo pipefail
umask 077

backup_dir=$(mktemp -d)
trap 'rm -rf -- "$backup_dir"' EXIT
archive="$backup_dir/synthetic.dump"

createdb -U orvilo orvilo_backup_source
createdb -U orvilo orvilo_backup_restore
psql -X -U orvilo -d orvilo_backup_source -v ON_ERROR_STOP=1 <<'SQL'
CREATE ROLE synthetic_support NOLOGIN;
CREATE EXTENSION pgcrypto;
CREATE TABLE guest_records (id bigint PRIMARY KEY, contact bytea NOT NULL);
INSERT INTO guest_records VALUES
    (1, pgp_sym_encrypt('deleted@example.invalid', 'synthetic-test-key')),
    (2, pgp_sym_encrypt('retained@example.invalid', 'synthetic-test-key'));
SQL

pg_dump -U orvilo --format=custom --no-owner --no-acl --file="$archive" orvilo_backup_source
test "$(stat -c '%a' "$backup_dir")" = 700
test "$(stat -c '%a' "$archive")" = 600
runuser -u nobody -- test ! -r "$archive"

pg_restore -U orvilo --no-owner --no-acl --exit-on-error --single-transaction \
    --dbname=orvilo_backup_restore "$archive"
test "$(psql -X -At -U orvilo -d orvilo_backup_restore -v ON_ERROR_STOP=1 \
    -c 'SELECT count(*) FROM guest_records')" = 2
test "$(psql -X -At -U orvilo -d orvilo_backup_restore -v ON_ERROR_STOP=1 \
    -c "SELECT has_table_privilege('synthetic_support', 'guest_records', 'SELECT')")" = f

# Simulate applying a deletion recorded after the snapshot, before serving traffic.
psql -X -U orvilo -d orvilo_backup_source -v ON_ERROR_STOP=1 \
    -c 'DELETE FROM guest_records WHERE id=1'
psql -X -U orvilo -d orvilo_backup_restore -v ON_ERROR_STOP=1 \
    -c 'DELETE FROM guest_records WHERE id=1'
test "$(psql -X -At -U orvilo -d orvilo_backup_restore -v ON_ERROR_STOP=1 \
    -c "SELECT id::text || ':' || pgp_sym_decrypt(contact, 'synthetic-test-key') FROM guest_records")" \
    = "2:retained@example.invalid"

rm -f -- "$archive"
test ! -e "$archive"
dropdb -U orvilo orvilo_backup_restore
dropdb -U orvilo orvilo_backup_source
psql -X -U orvilo -d postgres -v ON_ERROR_STOP=1 -c 'DROP ROLE synthetic_support'
echo "Synthetic backup exercise passed: archive permissions, restore, role access, and deletion replay and cleanup."
