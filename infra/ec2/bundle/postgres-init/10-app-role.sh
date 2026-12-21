#!/bin/sh
# Runs ONCE, when PostgreSQL initialises an EMPTY data folder (docker-entrypoint-initdb.d). Never on an existing DB.
# Creates the application role as the owner of database `unavora` WITHOUT superuser rights. Flyway (run by the API
# at startup) creates the schema as this role; pg_trgm is a trusted extension, so the owner may create it.
set -eu
: "${APP_DB_USER:?}"; : "${APP_DB_PASSWORD:?}"
psql -v ON_ERROR_STOP=1 --username postgres --dbname postgres \
  --set=app_user="$APP_DB_USER" --set=app_password="$APP_DB_PASSWORD" <<'SQL'
CREATE ROLE :"app_user" LOGIN PASSWORD :'app_password' NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION;
ALTER DATABASE unavora OWNER TO :"app_user";
REVOKE ALL ON DATABASE unavora FROM PUBLIC;
GRANT CONNECT, TEMPORARY ON DATABASE unavora TO :"app_user";
SQL
psql -v ON_ERROR_STOP=1 --username postgres --dbname unavora --set=app_user="$APP_DB_USER" <<'SQL'
ALTER SCHEMA public OWNER TO :"app_user";
SQL
echo "10-app-role: created role $APP_DB_USER (owner of database unavora, not a superuser)"
