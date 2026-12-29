#!/bin/bash
# Adds the notification-service client to a shop realm that was imported before the client existed. A new realm already
# has it (shop-realm.json). Safe to run again. From the repo root:
#   docker compose exec keycloak bash /scripts/add-notification-client.sh
set -euo pipefail

config=$(mktemp)
trap 'rm -f "$config"' EXIT
kcadm() { /opt/keycloak/bin/kcadm.sh "$@" --config "$config"; }

kcadm config credentials --server http://localhost:8080 --realm master \
  --user "$KC_BOOTSTRAP_ADMIN_USERNAME" --password "$KC_BOOTSTRAP_ADMIN_PASSWORD"

if kcadm get clients -r shop -q clientId=notification-service --fields clientId | grep -q notification-service; then
  echo "The notification-service client already exists. Nothing changed."
  exit 0
fi

kcadm create clients -r shop -f - <<JSON
{
  "clientId": "notification-service",
  "name": "notification-service",
  "description": "Confidential service client, client credentials only. Reads single orders (orders.read) for emails.",
  "enabled": true,
  "protocol": "openid-connect",
  "publicClient": false,
  "clientAuthenticatorType": "client-secret",
  "secret": "${KC_NOTIFICATION_SERVICE_CLIENT_SECRET}",
  "standardFlowEnabled": false,
  "directAccessGrantsEnabled": false,
  "implicitFlowEnabled": false,
  "serviceAccountsEnabled": true,
  "redirectUris": [],
  "webOrigins": [],
  "attributes": {},
  "defaultClientScopes": [
    "basic",
    "shop-api",
    "orders.read"
  ],
  "optionalClientScopes": [],
  "fullScopeAllowed": false
}
JSON
echo "Added the notification-service client."
