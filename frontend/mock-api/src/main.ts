import { createExternalIssuer } from "./external-issuer.ts";
import { createMockApi } from "./server.ts";

const port = Number(process.env.MOCK_API_PORT ?? 4000);
const publicUrl = process.env.MOCK_API_PUBLIC_URL ?? `http://localhost:${port}`;
const allowedOrigins = (process.env.MOCK_API_ALLOWED_ORIGINS ?? "http://localhost:3000,http://localhost:5174")
  .split(",")
  .map((origin) => origin.trim())
  .filter(Boolean);
const SWEEP_INTERVAL_MS = 30_000;

const KEY_RETRY_MS = 10_000;

// Optional: also accept access tokens from local Keycloak (MOCK_API_TRUSTED_ISSUER=http://localhost:8080/realms/shop).
const trustedIssuer = process.env.MOCK_API_TRUSTED_ISSUER?.replace(/\/$/, "");
const externalIssuer = trustedIssuer ? createExternalIssuer(trustedIssuer) : undefined;
const loadKeys = (): void => {
  externalIssuer?.refreshKeys().then(
    () => console.log(`mock-api trusts access tokens from ${trustedIssuer}`),
    () => setTimeout(loadKeys, KEY_RETRY_MS).unref(), // Keycloak may still be starting
  );
};
loadKeys();

const { server, store } = createMockApi({ publicUrl, allowedOrigins, externalIssuer });

// Saga timeout job: cancel orders stuck more than 15 minutes and release their stock.
setInterval(() => store.sweepStuckOrders(), SWEEP_INTERVAL_MS).unref();

server.listen(port, () => {
  console.log(`mock-api on ${publicUrl} (OIDC issuer ${publicUrl}/oidc, GraphQL ${publicUrl}/catalog/graphql)`);
});
