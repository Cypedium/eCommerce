# ADR 0010: A local nginx gateway in front of the Java services

- Status: Accepted
- Date: 2026-12-21

## Context

The storefront BFF and the admin SPA were built against the mock API (ADR 0001), and both still talked to it after the five Java services existed (ADR 0006). Each app has one API base URL, the way it will have one APIM URL in Azure. The services, though, listen on their own ports, 8101 to 8105. The admin SPA also calls the API from the browser, so whatever answers it must handle CORS.

A second gap showed up while connecting them. order-service's `POST /v1/checkout` never returns `nextAction`: payment-service prepares the Klarna page after it consumes `order.placed`, and the storefront must read it from `GET /v1/payments/{orderId}` (ADR 0005). The mock API returned `nextAction` from checkout, so the storefront never had that step.

## Decisions

1. **An nginx container in `docker-compose.yml` stands in for APIM locally** (`gateway`, `nginx:1.30-alpine`, port `GATEWAY_PORT`, default 8000).
   - It routes by path to the services on the host. `/catalog/graphql` goes to catalog-service's `/graphql`, the path APIM will publish. order-service gets `/v1/cart`, `/v1/checkout`, `/v1/orders` and `/v1/admin/orders`. inventory-service gets `/v1/admin/stock`. payment-service gets `/v1/payments`, `/v1/webhooks/klarna` and `/v1/test-payments`. fulfillment-service gets `/v1/pick-jobs`. Any other path gives a 404, and a service that is not running gives a 503, both as problem details.
   - It answers CORS for `http://localhost:5174` (the admin dev server) and removes the browser's `Origin` before forwarding, so the services need no CORS rules, as behind APIM.
   - It checks no tokens and has no rate limits. Every service still validates the JWT itself (CLAUDE.md §7), which is the real check.
   - The services stay on the host (IDE or `./mvnw spring-boot:run`), reached as `host.docker.internal`. `start.sh` writes the upstreams with that name's IPv4 address. Docker Desktop also gives it an IPv6 address it does not route, which made nginx fail one connection per service before falling back.
2. **The storefront BFF waits for the payment page after checkout.** When order-service's answer has no `nextAction`, the BFF reads `GET /v1/payments/{orderId}` every 300 ms for up to 10 s and returns the payment page as `nextAction`.
   - 404 (payment-service has not consumed `order.placed` yet) and `PENDING` mean "ask again". Any other status without a page (authorized, captured, failed) ends the wait, and the shopper goes to the order page.
   - After 10 s the BFF answers 503. The order is placed, and trying again on the checkout page sends the same `Idempotency-Key`, which returns the same order and waits again.
   - The checkout page is unchanged: it already redirected on `nextAction`.
3. **The mock API follows the real split.** Its checkout no longer returns `nextAction`, and it serves `GET /v1/payments/{orderId}` with payment-service's statuses and failure reasons. Frontend-only runs therefore go through the same BFF code as runs against the services.

Rejected:

- **A small Node proxy in the frontend workspace.** No new image, but it is code that needs its own tests, and it would sit in the frontend packages although it fronts the Java services.
- **One base URL per service in the frontends, and CORS in each Spring service.** The apps' configuration would no longer match the single APIM edge, and CORS rules would be spread over five services that never need them behind APIM.
- **Polling for the payment in the browser.** It needs a new BFF route and page logic. Waiting in the BFF keeps one request from the browser and keeps the provider URL handling on the server.

## Consequences

- `docker compose up` plus the five services is enough for the frontends to run against the real backend: set the apps' API URLs to `http://localhost:8000` (README, "Frontends against the Java services").
- A full order runs through the gateway from checkout to "Shipped": real Keycloak tokens, the payment simulator, the pick queue and the carrier simulator.
- The gateway's routing table must change when a service publishes a new path. APIM's configuration (`integration/`) will need the same routes; this file is the list to start from.
- A checkout now takes as long as order-service plus the time payment-service needs to prepare the payment page, usually well under a second. The p95 target in CLAUDE.md §10 is for the checkout API itself, which is unchanged.
- The storefront's sign-in callback is registered in Keycloak for `http://localhost:3000` only, so it must run on that port.
