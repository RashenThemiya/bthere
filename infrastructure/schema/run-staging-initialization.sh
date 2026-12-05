#!/bin/sh
# One-time initialization of the BThere staging database only. Never enable
# shell tracing here: database passwords are passed through the environment.
set +x
set -eu
umask 077

fail() { printf '%s\n' "$1" >&2; exit 1; }

: "${DB_HOST:?DB_HOST is required}"
: "${DB_ADMIN_PASSWORD:?DB_ADMIN_PASSWORD is required}"
: "${APP_DB_PASSWORD:?APP_DB_PASSWORD is required}"
: "${DB_SSL_CA:?DB_SSL_CA is required}"

# This is intentionally restricted to the staging identifier and region.
case "$DB_HOST" in
  bthere-staging-mysql.*.ap-south-1.rds.amazonaws.com) ;;
  *) fail 'Refusing to initialize: unexpected database hostname.' ;;
esac
[ -f "$DB_SSL_CA" ] || fail 'RDS CA bundle is missing.'
case "$APP_DB_PASSWORD" in
  *[!a-zA-Z0-9]*|'') fail 'Application password must contain only ASCII letters and digits.' ;;
esac
[ "${#APP_DB_PASSWORD}" -ge 32 ] && [ "${#APP_DB_PASSWORD}" -le 128 ] || fail 'Application password must be 32 to 128 characters.'

cd /migration
tr -d '\r' < SHA256SUMS | sha256sum -c - || fail 'Migration checksum verification failed.'

# The MariaDB client reads the password from its environment, never command-line
# arguments. These variables must be injected as task secrets, not overrides.
MYSQL_PWD=$DB_ADMIN_PASSWORD
export MYSQL_PWD
unset DB_ADMIN_PASSWORD
mysql_admin() {
  mariadb --protocol=TCP --host="$DB_HOST" --user=jobhubadmin \
    --ssl --ssl-verify-server-cert --ssl-ca="$DB_SSL_CA" \
    --batch --skip-column-names jobhub "$@"
}

table_count=$(mysql_admin --execute="SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'jobhub'" 2>/dev/null) || fail 'Could not verify the staging database using TLS.'
[ "$table_count" = 0 ] || fail 'Refusing to initialize a non-empty database.'

printf '%s\n' 'Applying V001 to the verified empty staging database.'
mysql_admin < V001__staging_empty_schema.sql || fail 'V001 failed; inspect the partial schema before taking further action.'
printf '%s\n' 'Applying V002.'
mysql_admin < V002__staging_integrity_constraints.sql || fail 'V002 failed; inspect the partial schema before taking further action.'

history=$(mysql_admin --execute="SELECT GROUP_CONCAT(version ORDER BY version SEPARATOR ',') FROM bthere_schema_history" 2>/dev/null) || fail 'Could not verify migration history.'
[ "$history" = '001,002' ] || fail 'Unexpected migration history; inspect before continuing.'

# Restrict the generated password alphabet above so it cannot change the SQL.
# Do not print query errors: SQL containing the password must never reach logs.
if ! printf "CREATE USER 'bthere_app'@'%%' IDENTIFIED BY '%s' REQUIRE SSL;\nGRANT SELECT, INSERT, UPDATE, DELETE ON jobhub.* TO 'bthere_app'@'%%';\n" "$APP_DB_PASSWORD" | mysql_admin >/dev/null 2>&1; then
  fail 'Application user creation failed; inspect database state without logging credentials.'
fi

MYSQL_PWD=$APP_DB_PASSWORD
export MYSQL_PWD
unset APP_DB_PASSWORD
if ! mariadb --protocol=TCP --host="$DB_HOST" --user=bthere_app \
  --ssl --ssl-verify-server-cert --ssl-ca="$DB_SSL_CA" \
  --batch --skip-column-names jobhub --execute='SELECT COUNT(*) FROM bthere_schema_history' >/dev/null 2>&1; then
  fail 'Application database user verification failed; inspect database state.'
fi
unset MYSQL_PWD
printf '%s\n' 'Staging schema and restricted database user initialized and verified.'
