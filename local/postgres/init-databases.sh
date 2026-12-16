#!/bin/bash
# Runs once, on the first start of an empty Postgres volume.
# One database per service (CLAUDE.md §4: a service never reads another service's database),
# each owned by its own login role. Keycloak gets its own database too.
set -euo pipefail

for name in catalog orders inventory payments fulfillment notifications keycloak; do
  psql -v ON_ERROR_STOP=1 --username postgres --dbname postgres \
    -v name="$name" -v password="$POSTGRES_SERVICE_PASSWORD" <<'SQL'
CREATE ROLE :"name" LOGIN PASSWORD :'password';
CREATE DATABASE :"name" OWNER :"name";
REVOKE ALL ON DATABASE :"name" FROM PUBLIC;
SQL
done
