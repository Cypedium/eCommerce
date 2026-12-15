import { createMockApi } from "./server.ts";

const port = Number(process.env.MOCK_API_PORT ?? 4000);
const publicUrl = process.env.MOCK_API_PUBLIC_URL ?? `http://localhost:${port}`;
const allowedOrigins = (process.env.MOCK_API_ALLOWED_ORIGINS ?? "http://localhost:3000,http://localhost:5174")
  .split(",")
  .map((origin) => origin.trim())
  .filter(Boolean);
const SWEEP_INTERVAL_MS = 30_000;

const { server, store } = createMockApi({ publicUrl, allowedOrigins });

// Saga timeout job: cancel orders stuck more than 15 minutes and release their stock.
setInterval(() => store.sweepStuckOrders(), SWEEP_INTERVAL_MS).unref();

server.listen(port, () => {
  console.log(`mock-api on ${publicUrl} (OIDC issuer ${publicUrl}/oidc, GraphQL ${publicUrl}/catalog/graphql)`);
});
