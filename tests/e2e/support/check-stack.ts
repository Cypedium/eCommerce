import {
  ADMIN_URL,
  GATEWAY_URL,
  ISSUER_URL,
  MAILPIT_URL,
  PAYMENT_PAGES_PATH,
  SERVICE_HEALTH_PORTS,
  STOREFRONT_URL,
  testUserPassword,
} from "./stack.ts";

const TIMEOUT_MS = 10_000;
/** A dev server compiles its first page on the first request. */
const FRONTEND_TIMEOUT_MS = 60_000;

type Check = () => Promise<string | undefined>;

const get = (url: string, timeoutMs = TIMEOUT_MS): Promise<Response> =>
  fetch(url, { redirect: "manual", signal: AbortSignal.timeout(timeoutMs) });

/** The problem if `url` does not answer 200, or nothing. */
const answers = (name: string, url: string): Check => async () => {
  const status = await get(url).then((response) => response.status, () => 0);
  if (status === 200) return undefined;
  return status === 0 ? `${name} is not running (${url})` : `${name} is not ready: ${url} answers ${status}`;
};

const storefrontUsesKeycloak: Check = async () => {
  const response = await get(`${STOREFRONT_URL}/auth/login`, FRONTEND_TIMEOUT_MS).catch(() => null);
  if (!response) return `storefront-web is not running (${STOREFRONT_URL})`;
  if (response.headers.get("location")?.startsWith(`${ISSUER_URL}/`)) return undefined;
  return "storefront-web does not sign in with Keycloak: check frontend/storefront-web/.env";
};

const adminUsesTheGateway: Check = async () => {
  const response = await get(`${ADMIN_URL}/config.json`, FRONTEND_TIMEOUT_MS).catch(() => null);
  if (!response) return `admin-web is not running (${ADMIN_URL})`;
  const config = (await response.json().catch(() => ({}))) as Record<string, unknown>;
  if (config.apiBaseUrl === GATEWAY_URL && config.oidcAuthority === ISSUER_URL) return undefined;
  return `admin-web does not use ${GATEWAY_URL} and Keycloak: check frontend/admin-web/config.local.json`;
};

/** With Klarna instead of the simulator there is no page on this path, so the API refuses the call for lack of a token. */
const paymentsAreSimulated: Check = async () => {
  const response = await get(`${GATEWAY_URL}${PAYMENT_PAGES_PATH}unknown`).catch(() => null);
  if (response?.status === 404 && response.headers.get("content-type")?.startsWith("text/html")) return undefined;
  return "payment-service does not use its payment simulator: remove PAYMENT_PROVIDER from .env and start it with the local profile";
};

/** Stops the run before anything is ordered if the stack cannot carry an order all the way. */
export default async function checkStack(): Promise<void> {
  testUserPassword();
  const run = (checks: Check[]) => Promise.all(checks.map((check) => check()));
  const problems = await run([
    answers("Keycloak", `${ISSUER_URL}/.well-known/openid-configuration`),
    answers("Mailpit", `${MAILPIT_URL}/api/v1/info`),
    answers("The gateway", `${GATEWAY_URL}/health`),
    ...Object.entries(SERVICE_HEALTH_PORTS).map(([name, port]) =>
      answers(name, `http://localhost:${port}/actuator/health/readiness`),
    ),
    storefrontUsesKeycloak,
    adminUsesTheGateway,
  ]);
  let found = problems.filter((problem) => problem !== undefined);
  // Only worth asking once payment-service and the gateway are up.
  if (found.length === 0) found = (await run([paymentsAreSimulated])).filter((problem) => problem !== undefined);
  if (found.length > 0) {
    throw new Error(`The local stack is not ready for the end-to-end test (see tests/e2e/README.md):\n- ${found.join("\n- ")}`);
  }
}
