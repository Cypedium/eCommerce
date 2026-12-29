import { existsSync } from "node:fs";
import { fileURLToPath } from "node:url";

/** Where the local stack runs. The frontends' and Keycloak's ports are fixed by Keycloak's redirect addresses. */
const ENV_FILE = fileURLToPath(new URL("../../../.env", import.meta.url));
if (existsSync(ENV_FILE)) process.loadEnvFile(ENV_FILE);

export const STOREFRONT_URL = "http://localhost:3000";
export const ADMIN_URL = "http://localhost:5174";
export const ISSUER_URL = "http://localhost:8080/realms/shop";
export const MAILPIT_URL = "http://localhost:8025";
export const GATEWAY_URL = `http://localhost:${process.env.GATEWAY_PORT || "8000"}`;
/** Path of the payment simulator's pages. The browser reaches them on payment-service's own address (PAYMENT_PUBLIC_URL). */
export const PAYMENT_PAGES_PATH = "/v1/test-payments/";

/** Management port of each service (health probes without a token). */
export const SERVICE_HEALTH_PORTS = {
  "catalog-service": 9101,
  "inventory-service": 9102,
  "order-service": 9103,
  "payment-service": 9104,
  "fulfillment-service": 9105,
  "notification-service": 9106,
  "integration-service": 9107,
} as const;

/** The password shared by Keycloak's test users. Never log it. */
export const testUserPassword = (): string => {
  const password = process.env.KC_TEST_USER_PASSWORD;
  if (!password) throw new Error("KC_TEST_USER_PASSWORD is not set. Fill it in in the .env file at the repo root.");
  return password;
};
