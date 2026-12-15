#!/bin/sh
# Creates the restricted database role the application connects with (P11 / 8). The role owns
# nothing and cannot switch the project separation off; migrations, partitions and retention keep
# using the schema owner. Its rights on the tables are granted by V32__row_level_security.sql.
#
# New installation: the postgres image runs this once, on an empty data directory (mounted into
# /docker-entrypoint-initdb.d). Existing installation: run it by hand, see deploy/APP_ROLE.md.
# Repeatable: an existing role gets the password and loses attributes it must not have.
#
# Environment:
#   FAULTLENS_APP_PASSWORD  password of the role (required)
#   PGUSER / PGDATABASE     superuser, or a user with CREATEROLE, and the FaultLens database; the
#                           defaults are the POSTGRES_USER / POSTGRES_DB of the image. PGHOST, PGPORT
#                           and PGPASSWORD are read by psql as usual.
set -eu

: "${FAULTLENS_APP_PASSWORD:?FAULTLENS_APP_PASSWORD is required (password of the faultlens_app role)}"
export FAULTLENS_APP_PASSWORD
export PGUSER="${PGUSER:-${POSTGRES_USER:-postgres}}"
export PGDATABASE="${PGDATABASE:-${POSTGRES_DB:-$PGUSER}}"

# psql reads the password from its environment (\getenv), so it is in no argument list; format(%L)
# quotes it; VERBOSITY terse keeps the statement out of an error message, and a superuser also keeps
# it out of the server log.
psql -X -q -v ON_ERROR_STOP=1 -v VERBOSITY=terse -v app_role=faultlens_app -o /dev/null <<'SQL'
\getenv app_password FAULTLENS_APP_PASSWORD

SELECT set_config(name, value, false)
  FROM (VALUES ('log_statement', 'none'), ('log_min_error_statement', 'panic'),
               ('log_min_duration_statement', '-1')) AS quiet (name, value)
 WHERE (SELECT rolsuper FROM pg_roles WHERE rolname = current_user);

SELECT format('CREATE ROLE %I LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE', :'app_role')
 WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = :'app_role')
\gexec

-- Only when needed: without being a superuser not even NOSUPERUSER may be set on an existing role.
SELECT format('ALTER ROLE %I NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE NOREPLICATION', :'app_role')
  FROM pg_roles
 WHERE rolname = :'app_role' AND (rolsuper OR rolbypassrls OR rolcreatedb OR rolcreaterole OR rolreplication)
\gexec

SELECT format('ALTER ROLE %I LOGIN PASSWORD %L', :'app_role', :'app_password')
\gexec
SQL

echo "Role faultlens_app is ready."
psql -X -A -t <<'SQL'
SELECT 'Note: ' || current_user || ' is no superuser, so the server may have logged the password. '
       'See "Managed or own database" in deploy/APP_ROLE.md.'
  FROM pg_roles WHERE rolname = current_user AND NOT rolsuper;
SQL
