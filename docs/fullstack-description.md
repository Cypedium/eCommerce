# Full stack overview

**Aurell Goods** is an online store where an order goes from checkout to "Shipped" with no manual step except the warehouse clicking "Packed". Behind the shop window are Java microservices that pass the order along with events and queues: stock is reserved, payment taken, a pick job created, a shipping label booked and the customer emailed.

It is a learning and portfolio project. Every external service runs in test or sandbox mode: Klarna for payments, PostNord for shipping.

Requirements: [PRD](../PRD%20E-commerce%20order%20fulfillment%20platform.md) · Rules for contributors and AI agents: [CLAUDE.md](../CLAUDE.md)

## Where the project is now

Phase **P1 (MVP), walking skeleton**: one signed-in shopper buys one product and the order reaches "Shipped" automatically, with every technology in its simplest useful form.

| Part | Status |
| --- | --- |
| Storefront (Nuxt) | ✅ Built: catalog, search, favorites, sale prices, cart, checkout, order tracking. The BFF caches catalog reads and checks request bodies with the shared rules. |
| Admin and warehouse app (Vue) | ✅ Built: orders, products, stock, pick queue, role-based pages |
| Mock API | ✅ Stands in for APIM, the services and sign-in, for frontend work without the Java services |
| Local gateway | ✅ nginx on port 8000 stands in for APIM, so both apps run against the Java services |
| Local stack (Docker) | ✅ Kafka, RabbitMQ, PostgreSQL, Redis, Keycloak, Mailpit |
| Sign-in | ✅ Both apps sign in with Keycloak locally. Staff who sign in at the storefront go straight to admin-web: admins to the orders page, warehouse staff to the warehouse page. Warehouse staff return to the storefront when they sign out. |
| Contracts | ✅ GraphQL, OpenAPI, the inventory gRPC service, every saga event schema and the RabbitMQ work messages |
| Shared Java starter | ✅ `platform-starter`: JWT security, problem-detail errors, health probes, transactional outbox, idempotent consumers |
| catalog-service | ✅ GraphQL catalog on Postgres, cursor-paged product list, admin mutations, stock from `inventory.stock-changed`; runs locally against Keycloak and Kafka |
| inventory-service | ✅ gRPC stock reservations (all or nothing, idempotent, 15-min expiry), admin stock API, saga events via the outbox, commit or release on payment events |
| order-service | ✅ Redis carts priced from the catalog, idempotent checkout with gRPC stock reservation, `order.placed` via the outbox, order history, saga state from payment and fulfillment events, 15-min payment timeout |
| payment-service | ✅ Klarna Hosted Payment Page in test mode, opened on `order.placed`; capture once both the approval and `inventory.stock-reserved` are in; status endpoint for the storefront; local payment simulator; 15-min deadline from the order |
| fulfillment-service | ✅ Pick jobs from `payment.captured` (order and SKUs read from order-service and catalog-service), warehouse claim and pack API, label requests and results on RabbitMQ with retry and dead-letter queues, `fulfillment.shipped` |
| notification-service | ✅ Order confirmed and order shipped emails (HTML and text) over SMTP, once per order, with retries and a dead-letter queue; Mailpit catches them locally |
| integration-service | ✅ Shipping labels from `label.request`, at most one per order, through a carrier workflow; simulated locally. 🔜 The Logic App for PostNord and the bridge to Azure |
| Frontends and services together | ✅ Both apps run against the Java services through the local gateway; after checkout the storefront BFF waits for the payment page. |
| CI: build, tests, type check and the end-to-end test on every pull request | ✅ |
| Helm, AKS, Azure integration | 🔜 Later in P1 |

## Architecture

```mermaid
flowchart LR
    SHOP([Shopper])
    STAFF([Admin / warehouse])

    subgraph FE[Frontends]
        SF[storefront-web<br/>Nuxt SSR + BFF]
        AW[admin-web<br/>Vue SPA]
    end

    IDP[Keycloak locally<br/>Entra External ID in Azure]
    APIM[Azure API Management<br/>nginx gateway locally]

    subgraph SVC[Spring Boot services]
        CAT[catalog-service<br/>GraphQL]
        ORD[order-service<br/>REST, saga]
        INV[inventory-service<br/>gRPC]
        PAY[payment-service<br/>Klarna test]
        FUL[fulfillment-service<br/>pick jobs]
        NOT[notification-service<br/>emails]
        INT[integration-service]
    end

    KAFKA[(Kafka<br/>events: facts)]
    RMQ[(RabbitMQ<br/>commands: work)]
    PG[(PostgreSQL<br/>one DB per service)]
    REDIS[(Redis<br/>carts)]
    AZ[Service Bus, Event Grid,<br/>Logic Apps, PostNord sandbox]

    SHOP --> SF
    STAFF --> AW
    SF -. sign-in .-> IDP
    AW -. sign-in .-> IDP
    SF --> APIM
    AW --> APIM
    APIM --> CAT
    APIM --> ORD
    APIM --> PAY
    APIM --> FUL
    ORD -->|gRPC reserve stock| INV
    ORD & INV & PAY & FUL --> KAFKA
    KAFKA --> CAT & ORD & INV & PAY & FUL & NOT
    FUL --> RMQ
    NOT <--> RMQ
    NOT -->|address, lines| ORD
    INT <-->|labels| RMQ
    INT --> AZ
    SVC --- PG
    ORD --- REDIS
```

- **REST** for carts, checkout, orders, admin and webhooks. **GraphQL** for catalog reads. **gRPC** only from order-service to inventory-service at checkout.
- **Kafka carries facts** (`order.placed`, `payment.captured`, …). **RabbitMQ carries work** (pick jobs, emails, label requests).
- Every service owns its own database and never reads another service's data.

The order's path through the services: [dataflow.md](dataflow.md). Sign-in step by step: [storefront](storefront-sign-in.md) and [admin](admin-sign-in.md).

## Tech stack and versions

✅ in use · 🔜 planned (pinned in [CLAUDE.md](../CLAUDE.md), not in the code yet)

### Frontend

| Technology | Version | Used for | Status |
| --- | --- | --- | --- |
| Node.js | 22.22.3+, 24.15+ or 26 (local: 26.15.0) | Runtime | ✅ |
| pnpm | 12.29.0 | Workspace and package manager | ✅ |
| TypeScript | 7.0.2 | All frontend code | ✅ |
| Nuxt | 4.7.1 (Nitro 2.14, h3 1.15) | Storefront: server rendering and BFF | ✅ |
| Vue | 3.5.47 | Both apps | ✅ |
| Vue Router | 5.7.1 | Both apps | ✅ |
| Pinia | 4.1.0 | State in both apps | ✅ |
| Vite | 8.4.4 | Admin app build and dev server | ✅ |
| oidc-client-ts | 3.5.0 | Admin sign-in (Authorization Code + PKCE) | ✅ |
| Vitest | 5.1.2 | Unit and integration tests | ✅ |
| @vitest/coverage-v8 | 5.1.2 | Line coverage (70% minimum) | ✅ |
| happy-dom | 21.0.4 | Browser environment for admin tests | ✅ |
| @vue/test-utils | 2.6.0 | Component tests | ✅ |
| Apollo Client | 4 | Not used: the storefront calls GraphQL from the server with `fetch` ([ADR 0001](adr/0001-mvp-frontend.md)) | — |

### Backend

| Technology | Version | Used for | Status |
| --- | --- | --- | --- |
| Java | 25 LTS (enforced by the build) | All services | ✅ |
| Spring Boot | 4.2.0 parent (Web, GraphQL, Kafka, AMQP, Security) | All services | ✅ |
| Spring gRPC | 1.1.2 (BOM) | order-service → inventory-service | ✅ client and server |
| Maven | 3.9.11 via wrapper (`./mvnw`) | Build | ✅ |
| Spring Boot DevTools | 4.2.0 | Fast restarts while developing catalog-service locally; not in the packaged jar | ✅ |
| Lombok | 1.18.48 (managed by Spring Boot) | Getters, constructor injection, loggers; rules in `lombok.config` and CLAUDE.md §8 | ✅ |
| JUnit + Testcontainers | 2.0.5 (managed by Spring Boot) | Integration tests (`*IT`) against real Kafka, RabbitMQ, Postgres, Keycloak | ✅ |
| Flyway | 12.11 (managed by Spring Boot) | Schema migrations; platform tables in their own `platform` schema ([ADR 0002](adr/0002-outbox-events-and-health-probes.md)) | ✅ |
| JaCoCo | 0.8.16 | `./mvnw verify` fails below 70% line coverage per module | ✅ |

### Data, messaging and identity

| Technology | Version (local) | Used for | Status |
| --- | --- | --- | --- |
| PostgreSQL | 19.0 (18 on Azure if 19 is not offered) | One database per service | ✅ |
| Redis | 8.12.2 | Carts and caching | ✅ order-service carts |
| Kafka | 4.4.0, KRaft mode (no ZooKeeper) | Order and stock events | ✅ |
| RabbitMQ | 4.4.2 | Work queues with retry and dead-letter | ✅ fulfillment-service, notification-service |
| Mailpit | 1.35.1 | Catches the emails locally | ✅ |
| Keycloak | 26.8.3 | Sign-in locally and in CI | ✅ |
| Entra External ID | — | Sign-in in Azure | 🔜 |
| Strimzi | 1.2 | Kafka on Kubernetes | 🔜 |

### Platform and operations

| Technology | Version | Used for | Status |
| --- | --- | --- | --- |
| Docker | Engine 29.10 (local) | Containers, local stack via Docker Compose | ✅ |
| GitHub | — | Repository, pull requests | ✅ |
| GitHub Actions | — | CI: build, tests, type check, end-to-end test. The image scan comes later. | ✅ |
| Kubernetes (AKS) | 1.37 | Hosting | 🔜 |
| Helm | 4 | Charts | 🔜 |
| Argo CD | 3.6 | GitOps deploys | 🔜 |
| KEDA | 2.21 | Scaling on queue length | 🔜 |
| Azure API Management | — | Gateway, JWT check | 🔜 |
| Azure Logic Apps (Standard), Service Bus, Event Grid | — | Carrier integration and the bridge to Azure | 🔜 |
| OpenTelemetry Java agent, Prometheus, Grafana, Azure Monitor | — | Tracing, metrics, dashboards | 🔜 |

### External services (test mode only)

| Service | Used for |
| --- | --- |
| Klarna (test mode) | Payments |
| PostNord (sandbox) | Shipping labels and tracking numbers |

## Repository layout

```
CLAUDE.md, README.md       rules and getting started
pom.xml, mvnw, .mvn/       Maven parent build for all Java modules
libs/platform-starter/     shared Spring Boot starter: JWT security, RFC 7807 errors, outbox, idempotent consumers
libs/test-support/         shared Testcontainers for integration tests (test scope)
services/catalog-service/  products, categories, prices (GraphQL)
services/inventory-service/ stock and reservations (gRPC, admin REST)
services/order-service/     carts, checkout, orders, saga state (REST)
services/payment-service/   payments through Klarna test mode (REST, Klarna webhook)
services/fulfillment-service/ pick jobs, label requests, shipments (REST, RabbitMQ)
services/notification-service/ order emails (Kafka, RabbitMQ, SMTP)
services/integration-service/ shipping labels (RabbitMQ, carrier workflow)
docker-compose.yml         local stack
local/                     Keycloak realm, Postgres and Kafka init scripts
libs/contracts/            GraphQL schema, OpenAPI specs, event schemas (contract first)
frontend/
├── storefront-web/        Nuxt storefront with BFF
├── admin-web/             Vue admin and warehouse app
├── mock-api/              local stand-in for APIM, services and sign-in
└── packages/shared/       shared types, money, status and date helpers, polling, catalog GraphQL client, request validation
docs/                      this overview, data flow, sign-in charts, ADRs
```

Still to come: the other services, `integration/`, `deploy/`, `infra/`, `tests/`.

## Run it locally

| What | Address |
| --- | --- |
| Storefront | http://localhost:3000 |
| Admin and warehouse app | http://localhost:5174 |
| Gateway to the Java services (APIM stand-in) | http://localhost:8000 |
| Mock API | http://localhost:4000 |
| Keycloak (realm `shop`, admin console at `/admin`) | http://localhost:8080 |
| RabbitMQ management | http://localhost:15672 |
| Emails (Mailpit) | http://localhost:8025 |
| PostgreSQL · Redis · Kafka | `localhost:5432` · `6379` · `9092` |

```bash
cp .env.example .env              # fill in the empty values
docker compose up -d --wait       # Kafka, RabbitMQ, Postgres, Redis, Keycloak, Mailpit
pnpm install
pnpm dev:mock-api                 # terminal 1
pnpm --filter storefront-web dev  # terminal 2
pnpm --filter admin-web dev       # terminal 3
```

Test users: `anna` and `bertil` (shoppers), `admin`, `warehouse`. Their password is `KC_TEST_USER_PASSWORD` in `.env`. To use Keycloak instead of the mock's built-in sign-in, see "Run the full stack locally" in the [README](../README.md).

## Quality

| Check | Command | Today |
| --- | --- | --- |
| Tests | `pnpm test` | 281 tests in 4 packages |
| Coverage (70% lines minimum) | `pnpm test:coverage` | storefront 99%, admin 96%, mock API 76%, shared 99% |
| Type check | `pnpm lint` | TypeScript 7; ESLint returns when it supports TS 7 |
| Build | `pnpm build` | Both apps |
| Java build | `./mvnw verify` (needs Docker) | `platform-starter` 76 tests, 91% lines; `catalog-service` 36 tests, 93% lines; `inventory-service` 15 tests, 92% lines; `order-service` 27 tests, 93% lines; `payment-service` 12 tests, 92% lines; `fulfillment-service` 19 tests, 94% lines; `notification-service` 14 tests, 94% lines; `integration-service` 32 tests, 97% lines |

## Documents

| Document | About |
| --- | --- |
| [README](../README.md) | Getting started, services, local stack |
| [CLAUDE.md](../CLAUDE.md) | Stack, rules, security, testing, Git workflow |
| [technical-description.md](technical-description.md) | How the system works inside: components, saga, reliability, security, data, testing |
| [dataflow.md](dataflow.md) | An order's path through the services |
| [kafka.md](kafka.md) | Every Kafka topic, producer and consumer in the code today |
| [kafka-producing-and-consuming.md](kafka-producing-and-consuming.md) | How a producer and a consumer are written, with code (Swedish: [kafka-producera-och-konsumera.md](kafka-producera-och-konsumera.md)) |
| [outbox-flow.md](outbox-flow.md) | How platform-starter's outbox and relay publish events, and the failure cases |
| [storefront-sign-in.md](storefront-sign-in.md) | Storefront sign-in through the BFF |
| [admin-sign-in.md](admin-sign-in.md) | Admin sign-in in the browser |
| [ADR 0001](adr/0001-mvp-frontend.md) | Frontend structure and tooling decisions |
| [ADR 0002](adr/0002-outbox-events-and-health-probes.md) | Outbox storage, JSON events, health probes |
| [ADR 0003](adr/0003-inventory-reservations.md) | Reservation rules: idempotency, commit on capture, late payments, expiry |
| [ADR 0004](adr/0004-order-service-checkout.md) | Checkout: catalog over GraphQL, Redis carts, idempotency, saga timeout |
| [ADR 0005](adr/0005-payment-service-klarna.md) | Payments: async pay link, Klarna HPP, unsigned callback check, simulator, VAT |
| [ADR 0006](adr/0006-fulfillment-service.md) | Fulfillment: order data, Kafka to RabbitMQ, retry and dead-letter queues, label reply, carrier simulator |
| [ADR 0007](adr/0007-kafka-listener-retries.md) | Kafka listener retries: unlimited backoff in platform-starter, every attempt logged, no dead-letter topic |
| [ADR 0008](adr/0008-storefront-bff-performance-and-validation.md) | Storefront: catalog cache in the BFF, product summaries, shared request validation, photo loading without `@nuxt/image` |
| [ADR 0009](adr/0009-cursor-paging.md) | Cursor paging: catalog `productPage` connection, keyset on creation order, `Link` header for REST lists later |
| [ADR 0010](adr/0010-local-api-gateway.md) | Local nginx gateway in front of the Java services; the storefront BFF waits for the payment page after checkout |
| [ADR 0011](adr/0011-payment-authorized-event.md) | `payment.authorized` stops the 15-minute saga and reservation timers |
| [ADR 0012](adr/0012-catalog-reads-need-only-a-token.md) | Catalog reads need a valid token, but no particular role or scope |
| [ADR 0013](adr/0013-notification-service.md) | Order emails: triggers, address read when sending, once per order, retries, SMTP |
| [ADR 0014](adr/0014-integration-service-labels.md) | Shipping labels: carrier workflow contract, at most one label, unknown outcomes, simulator |
| [platform-starter](../libs/platform-starter/README.md) | What every Java service gets from the shared starter |
| [catalog-service](../services/catalog-service/README.md) | Catalog API, events, configuration |
| [inventory-service](../services/inventory-service/README.md) | Reservation gRPC API, admin stock API, events, configuration |
| [order-service](../services/order-service/README.md) | Cart, checkout and order APIs, saga, configuration |
| [payment-service](../services/payment-service/README.md) | Payment status API, Klarna and the simulator, events, configuration |
| [fulfillment-service](../services/fulfillment-service/README.md) | Pick job API, saga flow, work queues, configuration |
| [notification-service](../services/notification-service/README.md) | Emails, retries, mail server settings, adding the Keycloak client |
| [integration-service](../services/integration-service/README.md) | Label booking, unknown outcomes, carrier settings, adding the database |
| [RabbitMQ contracts](../libs/contracts/amqp/README.md) | Work messages, retry and dead-letter topology |
| [Event contracts](../libs/contracts/events/README.md) | Kafka event schemas and rules |
