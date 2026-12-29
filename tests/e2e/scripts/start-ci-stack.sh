#!/usr/bin/env bash
# Starts the whole stack on a fresh CI runner for the end-to-end test: Docker, the seven services and both frontends.
# Expects the service jars and both frontends to be built. Logs go to LOG_DIR. Everything stops with the runner.
set -euo pipefail

cd "$(dirname "$0")/../../.."
: "${LOG_DIR:?set LOG_DIR to a directory for the logs}"

# It writes .env and config.local.json, which hold real settings on a developer's machine.
if [ "${CI:-}" != true ] || [ -e .env ] || [ -e frontend/admin-web/config.local.json ]; then
  echo "This script is for a fresh CI runner only. Locally, follow tests/e2e/README.md." >&2
  exit 1
fi
mkdir -p "$LOG_DIR"

readonly HEAP=-Xmx512m
readonly WAIT_SECONDS=180
readonly GATEWAY=http://localhost:8000
readonly ISSUER=http://localhost:8080/realms/shop
declare -A HEALTH_PORTS=(
  [catalog-service]=9101 [inventory-service]=9102 [order-service]=9103 [payment-service]=9104
  [fulfillment-service]=9105 [notification-service]=9106 [integration-service]=9107
)

# Passwords that exist only for this run. Masked, so they never show up in the public log.
for name in POSTGRES_PASSWORD POSTGRES_SERVICE_PASSWORD REDIS_PASSWORD RABBITMQ_PASSWORD KC_ADMIN_PASSWORD \
  KC_STOREFRONT_CLIENT_SECRET KC_ORDER_SERVICE_CLIENT_SECRET KC_FULFILLMENT_SERVICE_CLIENT_SECRET \
  KC_NOTIFICATION_SERVICE_CLIENT_SECRET KC_TEST_USER_PASSWORD NUXT_SESSION_PASSWORD; do
  value=$(openssl rand -hex 24)
  echo "::add-mask::$value"
  echo "$name=$value" >> .env
done
set -a
# shellcheck disable=SC1091
. ./.env
set +a

echo "Starting Docker"
docker compose up -d postgres
# Over TCP: while the image creates the databases, Postgres answers only on its socket, and restarts afterwards.
for _ in $(seq 60); do
  docker compose exec -T postgres pg_isready -q -h 127.0.0.1 -U postgres && break
  sleep 1
done
docker compose up -d --wait --wait-timeout "$WAIT_SECONDS" redis kafka rabbitmq mailpit keycloak gateway
docker compose run --rm kafka-init > "$LOG_DIR/kafka-init.log" 2>&1

echo "Starting the services and frontends"
for service in "${!HEALTH_PORTS[@]}"; do
  nohup java "$HEAP" -jar "services/$service/target/$service"-*.jar --spring.profiles.active=local \
    > "$LOG_DIR/$service.log" 2>&1 &
done

NUXT_API_BASE_URL=$GATEWAY \
  NUXT_CATALOG_GRAPHQL_URL=$GATEWAY/catalog/graphql \
  NUXT_OIDC_ISSUER=$ISSUER \
  NUXT_OIDC_SCOPE="openid profile email" \
  NUXT_OIDC_CLIENT_SECRET=$KC_STOREFRONT_CLIENT_SECRET \
  NUXT_SESSION_COOKIE_SECURE=false \
  nohup node frontend/storefront-web/.output/server/index.mjs > "$LOG_DIR/storefront-web.log" 2>&1 &

sed 's#http://localhost:4000#'"$GATEWAY"'#' frontend/admin-web/config.local.example.json > frontend/admin-web/config.local.json
nohup pnpm --filter admin-web preview > "$LOG_DIR/admin-web.log" 2>&1 &

for service in "${!HEALTH_PORTS[@]}"; do
  url="http://localhost:${HEALTH_PORTS[$service]}/actuator/health/readiness"
  until curl -sf -o /dev/null --max-time 5 "$url"; do
    if [ "$SECONDS" -gt $((WAIT_SECONDS * 2)) ]; then
      echo "::error::$service is not ready. Its log is in the end-to-end-logs artifact."
      tail -n 40 "$LOG_DIR/$service.log"
      exit 1
    fi
    sleep 2
  done
  echo "$service is ready"
done
echo "The stack is up after $SECONDS s"
