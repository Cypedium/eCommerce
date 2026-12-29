# CLAUDE.md

Guidance for Claude Code in this repository. This file overrides the generic Node/Express/React/MongoDB `CLAUDE.md` in a parent folder: this project is **Java/Spring Boot microservices + Nuxt/Vue**, not MERN.

Source of truth for requirements: [PRD: E-commerce order fulfillment platform](PRD%20E-commerce%20order%20fulfillment%20platform.md). Where the PRD lists an open question, the README's answer wins (see "Decisions" below).

## 1. What we are building

An online store where an order goes from checkout to "Shipped" with no manual step except the warehouse "packed" click. Learning/portfolio project: every external service (Klarna, PostNord) runs in **test or sandbox mode only**.

Current phase: **P1 (MVP) — walking skeleton.** One signed-in shopper buys one product and the order reaches "Shipped" automatically, with every technology in its simplest useful form. Do not build P2/P3 features unless asked.

## 2. Tech stack (pinned)

| Layer | Choice |
| --- | --- |
| Backend | Java 25 LTS (not 27), Spring Boot 4.2 (Web, GraphQL, Kafka, AMQP, Security), Spring gRPC 1.1, Maven, Lombok (version from the Spring Boot BOM) |
| Frontend | Nuxt 4.7 (SSR), Vue 3.5, Vite 8, Pinia 4, Vue Router 5, Apollo Client 4, TypeScript 7, pnpm |
| Data | PostgreSQL 19 (18 if Azure Flexible Server lacks 19), one DB per service; Redis 8 for carts/caching |
| Messaging | Kafka 4.4 (KRaft only, via Strimzi 1.2), RabbitMQ 4.4 |
| Identity | Entra External ID (Azure); Keycloak 26.8 locally and in CI only |
| Integration | Azure API Management, Logic Apps (Standard), Service Bus, Event Grid |
| Runtime | Docker, AKS (K8s 1.37), Helm 4, Argo CD 3.6, KEDA 2.21, GitHub Actions |
| Observability | OpenTelemetry Java agent, Prometheus, Grafana, Azure Monitor |

Do not add dependencies or change versions without asking.

## 3. Repository layout

```
services/              # one Spring Boot Maven module per service
libs/platform-starter/ # shared starter: security, tracing, outbox
libs/test-support/     # shared Testcontainers for integration tests (test scope)
libs/contracts/        # gRPC .proto, GraphQL schema, OpenAPI, Avro event schemas
frontend/              # pnpm workspace: storefront-web, admin-web, shared packages
integration/           # Logic Apps workflows, APIM config
deploy/                # Helm charts, Argo CD apps, operators
infra/                 # Azure IaC
local/keycloak/        # realm export with test users
tests/                 # contract + end-to-end tests
docs/adr/              # architecture decision records
docs/test-reports/     # nightly testreport-YYMMDD.md
docs/mockups/          # HTML mockups
```

Most of this does not exist yet. Create folders only as the task needs them, following this layout.

## 4. Services and ownership

| Service | Owns | Exposes | Consumes |
| --- | --- | --- | --- |
| storefront-web | Shopper UI | Nuxt SSR app (BFF for auth) | APIM |
| admin-web | Admin + warehouse UI (one app, role-based routes) | Vue SPA | APIM |
| catalog-service | Products, categories, prices | GraphQL | `inventory.stock-changed` |
| order-service | Carts, orders, saga state | REST | all order topics; gRPC → inventory |
| inventory-service | Stock, reservations | gRPC (`ReserveStock`, `ReleaseStock`) | `order.*` |
| payment-service | Payments, refunds | REST (Klarna webhook) | `inventory.stock-reserved` |
| fulfillment-service | Pick jobs, shipments | REST (warehouse UI) | `payment.captured`, `fulfillment.packed`, RabbitMQ `fulfillment.pick` and `label.result` |
| notification-service | Templates, delivery log | none | `payment.captured`, `fulfillment.shipped`, RabbitMQ `notify.email`; REST → order-service ([ADR 0013](docs/adr/0013-notification-service.md)) |
| integration-service | Label bookings; later the Kafka → Service Bus/Event Grid bridge | none | RabbitMQ `label.request`; HTTP → carrier workflow ([ADR 0014](docs/adr/0014-integration-service-labels.md)) |

- A service never reads another service's database. Cross-service data comes via API or events.
- `agent-service` is P2+; do not scaffold it in the MVP.

## 5. Protocol rules

- **REST** (JSON, OpenAPI 3, versioned `/v1`): cart, checkout, orders, admin, webhooks.
- **GraphQL**: catalog reads only: the storefront (product + price + stock in one query) and order-service's server-side price lookups for cart and checkout ([ADR 0004](docs/adr/0004-order-service-checkout.md)).
- **gRPC**: only order-service → inventory-service on the checkout path.
- **Kafka = facts** (events, past tense: `order.placed`). **RabbitMQ = commands/work** (pick jobs, emails, label requests). Never mix them up.
- Synchronous calls only where the user is waiting. Everything after payment flows through events and queues.
- Contracts live in `libs/contracts`. Change the contract first, then the code. Avro and API changes must be backward compatible.

## 6. Order saga (choreographed)

| Topic | Producer | Triggers |
| --- | --- | --- |
| `order.placed` | order-service | payment authorization |
| `inventory.stock-reserved` | inventory-service | payment capture |
| `inventory.reservation-failed` | inventory-service | order cancelled |
| `payment.authorized` | payment-service | saga timeout and reservation expiry stopped ([ADR 0011](docs/adr/0011-payment-authorized-event.md)) |
| `payment.captured` | payment-service | pick job enqueued |
| `payment.failed` | payment-service | stock released (compensation) |
| `fulfillment.packed` | fulfillment-service | label request |
| `fulfillment.shipped` | fulfillment-service | shipped email; order closed |

All topics are keyed by `orderId`. Every service must follow these reliability rules:

- **Transactional outbox**: state change and event row commit in one transaction; a relay publishes to Kafka. No dual writes.
- **Idempotent consumers**: store processed event IDs; ignore duplicates.
- **Checkout is idempotent** via the `Idempotency-Key` header.
- RabbitMQ queues: retry exchange (3 attempts, exponential backoff) + dead-letter queue.
- Reservations expire after 15 min; a saga timeout job cancels orders stuck >15 min in one state and releases stock. Exception: once the payment is authorized, both timers stop.

## 7. Security

- Every endpoint requires a valid token. No unauthenticated endpoints (except the Klarna webhook, which must verify the provider signature; Klarna's HPP callbacks are unsigned, so a per-payment URL secret plus a status fetch from Klarna stands in, [ADR 0005](docs/adr/0005-payment-service-klarna.md)).
- Each Spring service is an OAuth2 resource server and checks scopes/roles with `@PreAuthorize`, even though APIM also validates JWTs. Exception: catalog reads need only a valid token ([ADR 0012](docs/adr/0012-catalog-reads-need-only-a-token.md)).
- Roles: `customer`, `admin`, `warehouse`. Missing/invalid token → 401; wrong role → 403.
- Customers read only their own orders (`order.customerId == sub`), enforced in the service, never only in the UI.
- Storefront auth: Nuxt server acts as BFF; tokens stay server-side, browser gets only an HttpOnly session cookie. Admin SPA: Authorization Code + PKCE with `oidc-client-ts`, tokens in memory only (never localStorage).
- Service-to-service and gRPC: client-credentials JWT (gRPC via `authorization` metadata + server interceptor).
- Secrets: Azure Key Vault via CSI driver in the cloud, `.env` locally (never committed). No secrets in code, Helm values, logs or Git.
- Card data never touches our services (provider hosted fields, PCI SAQ A).
- Do not rely on Keycloak MFA anywhere (unpatched CVE-2026-148842).

## 8. Coding conventions

**Java/Spring**
- Constructor injection; no field `@Autowired`. Write it with Lombok `@RequiredArgsConstructor` on `final` fields.
- Lombok for boilerplate only: `@Getter`, `@RequiredArgsConstructor`, `@AllArgsConstructor`, `@NoArgsConstructor(access = PROTECTED)` for JPA entities and embeddables, `@Slf4j` for loggers. `@Data`, `@Value` and `@EqualsAndHashCode` are banned in `lombok.config` (they break JPA entities). Use records for DTOs, events and views. Never `@ToString` on anything holding personal data or secrets.
- Controllers thin; logic in services; persistence via Spring Data repositories.
- Centralized error handling (`@RestControllerAdvice`) returning RFC 7807 problem details.
- Validate input with Bean Validation at the edge.
- Shared concerns (security, tracing, outbox) belong in `libs/platform-starter`, not copied per service.
- Structured JSON logs; never log tokens, secrets or personal data.

**Frontend (TypeScript)**
- `<script setup lang="ts">`, Composition API, Pinia for state.
- Storefront catalog/product pages must be fully server-rendered with title, meta description and structured data (Lighthouse SEO ≥ 90).
- WCAG 2.1 AA for the storefront.
- API base URLs injected at runtime, not baked into the build.

## 9. Testing

- Java: JUnit + Testcontainers (Kafka, RabbitMQ, Postgres, Keycloak) for integration tests.
- Contract tests on every API and event (`tests/contract`).
- Frontend: `pnpm test`. End-to-end order-to-"Shipped": `tests/e2e`.
- Minimum 70% line coverage on service code. Add or update tests whenever logic changes.
- Tests must be deterministic; mock or sandbox all external providers.

| Suite | Command |
| --- | --- |
| All Java tests | `./mvnw verify` |
| One service | `./mvnw verify -pl services/<name>` |
| Frontend | `pnpm test` |
| Contract | `./mvnw verify -pl tests/contract` |
| E2E | `pnpm --dir tests/e2e test` |

Local stack: `docker compose up -d` (Kafka, RabbitMQ, Postgres, Redis, Keycloak).

## 10. MVP acceptance criteria (definition of done)

- Test-card checkout reaches "Shipped" with a tracking number; only "packed" is manual.
- Payment failure releases reserved stock within 30 s; order shows "Payment failed".
- Two shoppers buying the last unit at once: exactly one succeeds.
- No token → 401; customer token on admin endpoint → 403.
- Killing any one pod loses no orders; work resumes on restart.
- `helm install` brings up the stack on fresh AKS; `docker compose up` brings it up locally.
- p95 checkout latency < 800 ms at 20 orders/s; catalog GraphQL p95 < 300 ms.

## 11. Out of scope for the MVP

Multiple warehouses, split shipments, returns · marketplace sellers · promotions, coupons, tax engines · ERP / B2B intake · multi-region and canary releases · search engine (use Postgres filtering) · AI agents. Do not implement these unless explicitly asked.

## 12. Decisions (resolving PRD open questions)

- Learning/portfolio project; operators (Strimzi, RabbitMQ Cluster Operator) in the MVP rather than managed Kafka.
- Payment provider: **Klarna** (test mode). First carrier: **PostNord** (sandbox).
- Admin and warehouse share **one Vue app with role-based routes**.
- The Kafka/Azure bridge is named `integration-service` (PRD calls it `integration-bridge`).

Record new architectural decisions as ADRs in `docs/adr/`.

## 13. Git workflow

- `main` is protected. Never commit directly to `main`; work on `feature/<short-description>` or `fix/<short-description>` and open a PR.
- Conventional Commits (`feat:`, `fix:`, `refactor:`, `docs:`, `test:`, `chore:`), small and focused.
- Do not merge PRs, rewrite history, delete branches or modify `.github/workflows/` unless asked.
- CI must pass: build, tests, lint, image scan. Fix failures before moving on.
- Update the service README (API, events, env vars) when behavior changes.
