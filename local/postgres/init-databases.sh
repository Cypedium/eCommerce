#!/bin/bash
# Runs by itself on the first start of an empty Postgres volume. Safe to run again: it only adds what is missing, for
# a database that a newer service needs:  docker compose exec postgres bash /docker-entrypoint-initdb.d/init-databases.sh
# One database per service (CLAUDE.md §4: a service never reads another service's database),
# each owned by its own login role. Keycloak gets its own database too.
set -euo pipefail

for name in catalog orders inventory payments fulfillment notifications integration keycloak; do
  if [ "$(psql --username postgres --dbname postgres -tAc "select 1 from pg_database where datname = '$name'")" = 1 ]; then
    continue
  fi
  psql -v ON_ERROR_STOP=1 --username postgres --dbname postgres \
    -v name="$name" -v password="$POSTGRES_SERVICE_PASSWORD" <<'SQL'
CREATE ROLE :"name" LOGIN PASSWORD :'password';
CREATE DATABASE :"name" OWNER :"name";
REVOKE ALL ON DATABASE :"name" FROM PUBLIC;
SQL
  echo "Created database $name."
done
