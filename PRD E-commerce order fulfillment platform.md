# PRD: E-commerce order fulfillment platform

Dec 10, 2026 · @Mike · Status: Draft

## Overview

We will build an online store whose orders flow through inventory, payment, warehouse and carrier steps without manual work. The backend is Java microservices and the storefront is Nuxt (server-rendered Vue) and the admin app is one Vue.js SPA with role-based routes for admins and warehouse staff. The MVP ships a thin, working slice of every core technology. Later phases add scale and resilience, plus partner integrations.

**Problem.** Small and mid-size merchants run orders through spreadsheets, email and manual carrier bookings. Stock is oversold, customers get no status updates, and every new sales channel means another hand-built integration.

**Goals**

- An order goes from checkout to shipped with no manual step in the happy path.
- No overselling: stock is reserved at checkout and released if payment fails.
- Customers and admins see order status in near real time.
- Partners (sellers, carriers, ERP) connect through managed APIs and workflows, not custom code.

**Tech stack**

| Layer | Choice | Version (latest stable, 10 Dec 2026) |
| --- | --- | --- |
| Storefront | Nuxt (Vue, SSR, Nitro server), Pinia, Apollo Client | Nuxt 4.7.1, Vue 3.5, Pinia 4.1, Apollo Client 4.3 |
| Admin app | Vue SPA with Vite, Pinia, Vue Router | Vite 8.4, Vue Router 5.6 |
| Frontend language | TypeScript | TypeScript 7.0 |
| Backend | Java, Spring Boot (Web, GraphQL, Kafka, AMQP, Security), Spring gRPC | Java 25 LTS, Spring Boot 4.2.0, Spring gRPC 1.1 (auto-configured by Spring Boot since 4.1) |
| Data | PostgreSQL per service, Redis for carts and caching | PostgreSQL 19 (use 18 if Azure Flexible Server does not offer 19 yet), Redis 8.12 |
| Messaging | Apache Kafka (domain events, KRaft only), RabbitMQ (work queues) | Kafka 4.4, Strimzi 1.2, RabbitMQ 4.4 |
| Identity | Entra External ID; Keycloak for local dev; Spring Security resource servers | Keycloak 26.8.2; Entra is a managed service |
| Integration | API Management, Logic Apps (Standard), Service Bus, Event Grid | Managed Azure services, no version to pin |
| Runtime | Docker, AKS, Helm, Argo CD, KEDA, GitHub Actions | Kubernetes 1.37, Helm 4.3, Argo CD 3.6, KEDA 2.21 |
| Observability | OpenTelemetry Java agent, Prometheus, Grafana, Azure Monitor | OTel Java agent 2.34; Prometheus and Grafana as Azure managed services |

Java 27 is newer but not LTS, so the platform stays on Java 25. Strimzi 1.2 shipped before Kafka 4.4, so run the newest Kafka version that Strimzi release supports.

## MVP

The MVP is a walking skeleton. A signed-in customer can buy one product, and the order reaches "Shipped" automatically. All nine technologies are in the path, each in its simplest useful form. The target is 10 weeks with 3 to 4 engineers.

### MVP scope

| Capability | In the MVP | Technology it proves |
| --- | --- | --- |
| Browse catalog | Server-rendered product list and product pages, data from one GraphQL query | GraphQL, Nuxt SSR |
| Cart and checkout | Add to cart, checkout, one shipping address | REST, Vue |
| Sign in | Customer sign-up and sign-in; admin role | OAuth2/OIDC (Authorization Code + PKCE) |
| Stock reservation | Checkout reserves stock synchronously | gRPC |
| Payment | Klarna payment in test mode (BankID for Swedish bank payments) | REST (Klarna webhook) |
| Order lifecycle | `OrderPlaced` → `StockReserved` → `PaymentCaptured` → `OrderShipped` | Kafka, event-driven saga |
| Warehouse work | Pick-and-pack job per order; admin marks it packed | RabbitMQ |
| Shipping label | Logic App calls the PostNord sandbox and returns a tracking number | Azure Logic Apps |
| Public API edge | All browser and partner traffic goes through one gateway | Azure API Management |
| Order status | Customer order page and admin order list | REST, Vue |
| Email | Confirmation and shipped emails | RabbitMQ |
| Deploy | All services on one AKS cluster via Helm | Kubernetes |

### MVP user stories

1. As a shopper, I can browse products and see price and stock so that I know what I can buy.
2. As a shopper, I can sign in with email or a social account so that my orders are saved.
3. As a shopper, I can check out with a card and get an order number right away.
4. As a shopper, I get an email when my order is confirmed and when it ships, with a tracking number.
5. As a shopper, I can see my orders and their current status.
6. As an admin, I can create and edit products and stock levels.
7. As a warehouse worker, I see a queue of orders to pack and can mark one as packed.
8. As an admin, I can see every order, its status history, and any failed step.

### MVP acceptance criteria

- [ ] A test card checkout moves the order to "Shipped" with a tracking number, with only the "packed" click done by hand.
- [ ] If payment fails, the reserved stock is released within 30 seconds and the order shows "Payment failed".
- [ ] Two shoppers buying the last unit at the same time: exactly one succeeds.
- [ ] Every API call without a valid token returns 401; customer tokens cannot call admin endpoints (403).
- [ ] Killing any one service pod loses no orders; work resumes when the pod restarts.
- [ ] `helm install` brings up the full stack on a fresh AKS cluster; `docker compose up` brings it up locally.
- [ ] p95 checkout API latency under 800 ms at 20 orders per second.
- [ ] Product and category pages return full server-rendered HTML with title, meta description and structured data (Lighthouse SEO score 90 or higher).

### Out of scope for the MVP

- Multiple warehouses, split shipments and returns
- Third-party sellers (marketplace)
- Promotions, coupons and tax engines
- ERP integration and B2B order intake
- Multi-region deployment and canary releases
- Search engine (catalog filtering uses Postgres only)

### MVP milestones

| Week | Milestone |
| --- | --- |
| 1–2 | Repo, CI, local docker compose, Keycloak, AKS cluster, Helm base chart |
| 3–4 | Catalog (GraphQL) and storefront pages; cart and order REST APIs |
| 5–6 | Inventory gRPC service; Kafka order saga; payment in test mode |
| 7–8 | Fulfillment via RabbitMQ; Logic App carrier label; emails |
| 9 | APIM in front; admin app; end-to-end tests |
| 10 | Load test, hardening, demo |

## Personas and user journeys

| Persona | Goal | Main surface |
| --- | --- | --- |
| Shopper | Find a product, pay quickly, know when it arrives | Storefront (Nuxt) |
| Store admin | Keep catalog and stock correct; fix stuck orders | Admin app (Vue) |
| Warehouse worker | Pick and pack the next order fast | Warehouse view in the admin app (tablet) |
| Third-party seller (phase 3) | List products and receive orders for them | Partner API through APIM, webhooks |
| Carrier / ERP (phase 2–3) | Exchange labels, tracking and invoices | Logic Apps, Service Bus |

**Shopper journey.** Browse → add to cart → sign in → checkout → confirmation email → shipped email with tracking → delivered.

**Admin journey.** Sign in → dashboard of orders by status → open a failed order → see which saga step failed → retry or cancel and refund.

**Warehouse journey.** Open the pick queue → claim the oldest job → scan items → mark packed → label prints automatically.

## Functional requirements

Requirements are grouped by domain. Each has an ID and the phase it ships in (P1 = MVP).

| ID | Domain | Requirement | Phase |
| --- | --- | --- | --- |
| CAT-1 | Catalog | Products with name, description, images, price, attributes and categories | P1 |
| CAT-2 | Catalog | Storefront reads catalog, price and stock in one GraphQL query | P1 |
| CAT-3 | Catalog | Full-text search and faceted filters | P2 |
| CAT-4 | Catalog | Sellers manage their own products through the partner API | P3 |
| CRT-1 | Cart | Guest cart that merges into the user cart at sign-in | P1 |
| CRT-2 | Cart | Carts expire after 30 days of inactivity | P2 |
| ORD-1 | Orders | Checkout creates an order idempotently (Idempotency-Key header) | P1 |
| ORD-2 | Orders | Order status history visible to customer and admin | P1 |
| ORD-3 | Orders | Customer can cancel before the order is packed | P2 |
| ORD-4 | Orders | Returns and refunds (RMA flow) | P3 |
| INV-1 | Inventory | Reserve stock at checkout; release on failure or timeout (15 min) | P1 |
| INV-2 | Inventory | Stock per warehouse; route orders to the nearest warehouse with stock | P2 |
| INV-3 | Inventory | Low-stock alerts to admins | P2 |
| PAY-1 | Payment | Klarna payment in test mode, with webhook confirmation | P1 |
| PAY-2 | Payment | Refunds, partial captures | P2 |
| FUL-1 | Fulfillment | Pick-and-pack job per order, claimed by one worker at a time | P1 |
| FUL-2 | Fulfillment | Shipping label and tracking number from a carrier | P1 (PostNord) / P2 (several) |
| FUL-3 | Fulfillment | Split shipments across warehouses | P3 |
| NOT-1 | Notifications | Email on confirmed, shipped, delivered | P1 |
| NOT-2 | Notifications | SMS and user notification preferences | P2 |
| ADM-1 | Admin | Order dashboard with filters by status and date | P1 |
| ADM-2 | Admin | Retry or compensate a failed saga step from the UI | P2 |
| PTN-1 | Partners | Partner API with keys, quotas and docs in an APIM developer portal | P3 |
| PTN-2 | Partners | Webhooks to sellers on order events | P3 |
| PTN-3 | Partners | ERP sync of orders and invoices | P3 |

## Architecture

Each business domain is its own Spring Boot service with its own Postgres database. Services talk synchronously only where the user is waiting. Everything else flows through events.

```mermaid
%% Users wait only on REST, GraphQL and gRPC; the rest flows through events. Azure services: APIM, Entra ID, Logic Apps.
flowchart TB
    storefront["Storefront (Nuxt)"] --> apim
    admin["Admin app (Vue)"] --> apim
    partners["Partners (P3)"] --> apim
    apim["Azure API Management<br/><small>JWT check, rate limits, routing</small>"]
    apim -.- entra["Entra ID<br/><small>OIDC tokens</small>"]
    subgraph aks["AKS cluster"]
        catalog["Catalog<br/><small>GraphQL</small>"]
        orders["Orders<br/><small>REST + saga</small>"]
        inventory["Inventory<br/><small>gRPC</small>"]
        payment["Payment<br/><small>REST, webhook</small>"]
        fulfillment["Fulfillment<br/><small>REST</small>"]
        kafka[["Kafka · domain events (order.placed, payment.captured …)"]]
        rabbit[["RabbitMQ · work queues (pick jobs, emails, label requests)"]]
        notification["Notification service"]
        label["Label request consumer"]
    end
    apim --> catalog & orders & payment & fulfillment
    orders -- gRPC --> inventory
    catalog & orders & inventory & payment & fulfillment <--> kafka
    kafka --> rabbit
    rabbit --> notification & label
    label --> logic["Logic Apps"] --> carrier["Carrier API"]
```

The browser waits only on the calls above the Kafka bar. Everything from payment onward moves through Kafka events and RabbitMQ work queues.

### Services

| Service | Owns | Exposes | Consumes |
| --- | --- | --- | --- |
| storefront-web | Shopper UI | Nuxt app (SSR on a Node server) | APIM (REST, GraphQL) |
| admin-web | Admin and warehouse UI | Vue SPA | APIM (REST, GraphQL) |
| catalog-service | Products, categories, prices | GraphQL | Kafka `inventory.stock-changed` |
| order-service | Carts, orders, saga state | REST | Kafka (all order topics), gRPC to inventory |
| inventory-service | Stock and reservations | gRPC | Kafka `order.*` |
| payment-service | Payments, refunds | REST (Klarna webhook) | Kafka `inventory.stock-reserved` |
| fulfillment-service | Pick jobs, shipments | REST (warehouse UI) | Kafka `payment.captured`, RabbitMQ `fulfillment.pick` |
| notification-service | Templates, delivery log | none | RabbitMQ `notify.email` |
| agent-service (P2) | Agent runs, proposals, audit log | REST (admin approvals, storefront chat) | Kafka `order.*`, `payment.*`, `fulfillment.*`; service APIs through APIM |

### Which protocol where

| Protocol | Used for | Why |
| --- | --- | --- |
| REST (JSON, OpenAPI 3) | Cart, checkout, orders, admin, webhooks | Simple for browsers and partners; easy to publish in APIM |
| GraphQL | Catalog reads for the storefront | One round trip for product + price + stock; the client picks fields |
| gRPC (Protobuf) | order-service → inventory-service `ReserveStock`, `ReleaseStock` | Low latency on the checkout path; strict contract |
| Kafka | Domain events (facts that happened) | Durable, replayable, many consumers, ordered per order ID |
| RabbitMQ | Commands and work (pick jobs, emails, label requests) | Per-message acks, retries with backoff, dead-letter queues, competing workers |

### Event-driven order saga

The order saga is choreographed: each service reacts to events and emits its own. order-service keeps a read model of saga state for the status page and for timeouts.

| Kafka topic | Producer | Key | Triggers |
| --- | --- | --- | --- |
| `order.placed` | order-service | orderId | Payment authorization |
| `inventory.stock-reserved` | inventory-service | orderId | Payment capture |
| `inventory.reservation-failed` | inventory-service | orderId | Order cancelled |
| `payment.captured` | payment-service | orderId | Pick job enqueued |
| `payment.failed` | payment-service | orderId | Stock released (compensation) |
| `fulfillment.packed` | fulfillment-service | orderId | Label request |
| `fulfillment.shipped` | fulfillment-service | orderId | Shipped email; order closed |

**Reliability rules**

- Transactional outbox in every service: the state change and the event row commit together, then a relay publishes to Kafka. No dual writes.
- Consumers are idempotent: processed event IDs are stored, so duplicates are ignored.
- Events use Avro with a schema registry and backward-compatible changes only.
- RabbitMQ queues have a retry exchange (3 attempts, exponential backoff) and a dead-letter queue shown in the admin app.
- A saga timeout job cancels orders stuck more than 15 minutes in one state and releases stock.

## AI agents

Agents start in P2 and take over the exceptions that the automated saga cannot resolve. The MVP ships with no product agents, so the 10-week walking skeleton keeps its scope; its only agent is the nightly test agent in CI/CD.

| Agent | What it does | Reads and acts through | Phase |
| --- | --- | --- | --- |
| Order exception agent | Detects stuck or failed sagas (payment declined, stock-out after reservation, label error), finds the cause, then retries or proposes a fix to an admin | Kafka `order.*`, `payment.*`, `fulfillment.*`; order-service and fulfillment-service REST | P2 |
| Customer support agent | Answers "where is my order?" and starts returns; refunds above a set limit go to a person | order-service, fulfillment tracking, notification-service | P2 |
| Shopper assistant | Helps shoppers find products in the storefront and adds them to the cart; never checks out | catalog-service GraphQL, cart REST | P3 |
| Inventory agent | Flags low stock and slow sellers, and drafts reorder suggestions for an admin | inventory-service gRPC, `inventory.stock-changed` | P3 |
| Catalog enrichment agent | Drafts product descriptions, attributes and SEO text for sellers | catalog-service GraphQL | P3 |

**How agents fit the platform**

- One new `agent-service` (Java, Spring Boot, the shared starter) hosts all agents. Its tools are the existing service APIs, called through APIM; agents get no direct database access.
- Each agent has its own Keycloak service account with narrow scopes. The support agent can read orders but cannot write to payment-service.
- Refunds, cancellations and stock changes are proposals. An admin approves them in admin-web before any service acts.
- Agents consume Kafka topics and publish `agent.action-proposed` and `agent.action-taken`, which gives a full audit trail.
- A strong model (for example Claude Sonnet 5.5) handles diagnosis and support; a cheaper one (Claude Haiku 5.5) classifies and routes.
- Every agent has a kill switch (a feature flag) and must pass a replay set of past incidents before each release.

## Security: OAuth2 and OIDC

Every call carries a token issued by one identity provider, and every service validates it. Microsoft Entra External ID is the provider in Azure; Keycloak plays that role locally and in CI.

| Caller | Flow | Token holds |
| --- | --- | --- |
| Storefront (Nuxt) and admin SPA (Vue) | Storefront: Authorization Code flow run by the Nuxt server as a BFF; tokens stay server-side and the browser holds only an HttpOnly session cookie. Admin: Authorization Code + PKCE with `oidc-client-ts`, short-lived tokens in memory | `sub`, email, roles (`customer`, `admin`, `warehouse`) |
| Service to service | Client Credentials | Scopes such as `inventory.reserve`, `payment.refund` |
| gRPC calls | Same client-credentials JWT in the `authorization` metadata | Scopes, checked by a gRPC server interceptor |
| Partner API (P3) | Client Credentials per partner, plus an APIM subscription key | `seller_id`, scopes such as `catalog.write` |
| Logic Apps | Managed identity | Azure RBAC role on Service Bus and the APIM backend |

- APIM runs `validate-jwt` at the edge. Each Spring service is still a resource server (`spring-boot-starter-oauth2-resource-server`) and checks scopes with `@PreAuthorize`. Defense in depth: the gateway is not the only check.
- Customers can only read their own orders (`order.customerId == sub`), enforced in the service, not the UI.
- Secrets live in Azure Key Vault and reach pods via the CSI driver. No secrets in Helm values or Git.
- Card data never touches our services. Klarna's hosted payment widget keeps us at PCI DSS SAQ A.
- Kafka uses SASL/OAUTHBEARER or mTLS; RabbitMQ uses TLS with a user per service and per-vhost permissions.

Keycloak is used only for local dev and CI. Keycloak 26.8.2 has an unpatched MFA-bypass flaw (CVE-2026-148842, disclosed 9 Dec 2026), so no environment may rely on Keycloak MFA until a fixed release ships.

## Azure Integration Services

Azure Integration Services handles the parts of the system that face the outside world: the API edge, partner workflows and cross-company messaging. The core services stay plain Spring Boot, so they also run locally without Azure.

| Component | Role in the platform | Phase |
| --- | --- | --- |
| API Management | Single edge for SPAs and partners: JWT validation, rate limits, CORS, versioning (`/v1`), OpenAPI and GraphQL APIs imported, developer portal for partners | P1 (edge) / P3 (portal) |
| Logic Apps (Standard) | Carrier workflows: create label, poll tracking, map carrier status to `fulfillment.shipped` / `delivered`. Later the ERP sync and invoice export | P1 (PostNord) / P2–P3 |
| Service Bus | Reliable B2B channel: partner order intake queue, ERP topic with sessions for ordered delivery per account | P3 |
| Event Grid | Outbound webhooks to sellers on order events, with retry and dead-lettering; reacts to product image uploads in Blob Storage (thumbnails) | P2–P3 |

**Bridging Kafka and Azure.** A small `integration-bridge` service consumes the Kafka topics partners care about and publishes them to Service Bus and Event Grid. It also turns inbound Service Bus messages into REST commands on order-service. This keeps Kafka internal and gives partners an Azure-native contract.

**Carrier flow (MVP).** fulfillment-service puts a `label.request` message on RabbitMQ → a consumer calls the Logic App HTTP trigger through APIM → the Logic App calls the PostNord sandbox and returns the label PDF URL and tracking number → fulfillment-service stores them and emits `fulfillment.shipped`.

## Kubernetes, delivery and observability

Everything runs on AKS, deployed by GitOps: Git is the source of truth and Argo CD syncs the cluster to it.

**Cluster layout**

- Namespaces per domain: `catalog`, `orders`, `inventory`, `payments`, `fulfillment`, `notify`, `web`, plus `platform` for shared tooling.
- Kafka runs on Strimzi and RabbitMQ on the RabbitMQ Cluster Operator in the MVP. In P2 they can move to Confluent Cloud or Event Hubs (Kafka endpoint) to cut ops work.
- PostgreSQL is Azure Database for PostgreSQL Flexible Server, one database per service. Redis is Azure Managed Redis.
- NGINX or Application Gateway for Containers sits behind APIM as ingress. Network policies deny traffic between namespaces by default.
- Workload Identity gives pods Azure access without stored keys.

**Scaling**

- HPA on CPU for the REST, GraphQL and gRPC services.
- KEDA scales consumers on Kafka consumer lag and RabbitMQ queue length.
- PodDisruptionBudgets and at least 2 replicas for every service on the checkout path.

**CI/CD**

1. GitHub Actions builds each service with Maven, runs unit tests and Testcontainers integration tests (Kafka, RabbitMQ, Postgres, Keycloak), and builds images with Jib.
2. Images are scanned (Trivy), signed (cosign) and pushed to Azure Container Registry.
3. The pipeline bumps the image tag in the GitOps repo; Argo CD syncs dev automatically and staging and prod after approval.
4. P2 adds canary releases with Argo Rollouts, using error rate and p95 latency as gates.
5. A nightly test agent runs at 02:00 Stockholm time from the MVP onward. A scheduled GitHub Actions workflow runs every test suite on `main` (unit, integration, contract, e2e); an AI agent then reads the results and writes `docs/test-reports/testreport-YYMMDD.md` for that night's date, for example `testreport-261211.md` on 11 Dec 2026. The report lists pass and fail counts per service, each failed test with its likely cause, flaky tests, and coverage against the 70% target. The agent commits the report and opens a GitHub issue when anything fails.

**Frontend build.** The Nuxt storefront runs as a Node (Nitro) server in its own deployment, scaled by HPA, with stale-while-revalidate route caching for catalog pages. The admin app is built with Vite and served as static files from an NGINX container. API base URLs are injected at runtime, so one image runs in every environment.

**Observability**

- OpenTelemetry Java agent in every service. Traces cross REST, gRPC, Kafka headers and RabbitMQ headers, so one checkout is one trace.
- Metrics in Prometheus and Grafana; logs as JSON to Azure Monitor / Log Analytics.
- Business dashboards: orders per minute, saga step latency, stuck orders, DLQ depth, consumer lag.
- Alerts: checkout error rate above 2% for 5 minutes, DLQ depth above 0, consumer lag above 1,000 messages.

## Repository structure

All code lives in one monorepo, but each service builds, tests and deploys on its own. Java services are Maven modules; the two frontends are a pnpm workspace.

```text
ecommerce-platform/
├── services/                      # Java 25, Spring Boot 4.2, one Maven module each
│   ├── catalog-service/
│   │   ├── src/main/java/.../catalog/
│   │   │   ├── api/               # GraphQL resolvers, REST controllers
│   │   │   ├── domain/            # entities and business rules
│   │   │   ├── messaging/         # Kafka and RabbitMQ producers, consumers, outbox
│   │   │   └── persistence/       # repositories
│   │   ├── src/main/resources/    # application.yml, db/migration (Flyway)
│   │   ├── src/test/
│   │   └── Dockerfile
│   ├── order-service/             # same layout as catalog-service
│   ├── inventory-service/
│   ├── payment-service/
│   ├── fulfillment-service/
│   ├── notification-service/
│   ├── integration-service/       # Kafka to Service Bus bridge, label.request consumer
│   └── agent-service/             # P2: AI agents
├── libs/
│   ├── platform-starter/          # shared Spring Boot starter: security, tracing, outbox
│   └── contracts/
│       ├── proto/                 # gRPC (inventory)
│       ├── graphql/               # catalog schema
│       ├── openapi/               # REST specs
│       └── events/                # Kafka and RabbitMQ message schemas
├── frontend/                      # pnpm workspace, TypeScript 7
│   ├── storefront-web/            # Nuxt 4 (SSR)
│   ├── admin-web/                 # Vue SPA (Vite)
│   └── packages/
│       ├── ui/                    # shared Vue components
│       └── api-client/            # TypeScript client generated from libs/contracts
├── integration/
│   ├── logic-apps/                # Logic Apps Standard workflows (carrier flow)
│   └── apim/                      # APIM APIs, policies, products
├── deploy/
│   ├── helm/
│   │   ├── base-chart/            # one shared chart for every service
│   │   └── values/                # dev, staging, prod values per service
│   ├── argocd/                    # Argo CD applications
│   └── operators/                 # Strimzi, RabbitMQ Cluster Operator, KEDA
├── infra/                         # Azure infrastructure as code: AKS, APIM, Key Vault, PostgreSQL
├── local/
│   └── keycloak/                  # realm export for local sign-in
├── tests/
│   ├── contract/                  # API and event contract tests
│   └── e2e/                       # MVP path: order to "Shipped"
├── docs/
│   ├── adr/                       # architecture decision records
│   └── test-reports/              # nightly testreport-YYMMDD.md files
├── .github/workflows/             # CI per service and frontend, plus nightly-tests.yml
├── README.md                      # project overview, local setup, how to run tests
├── docker-compose.yml             # full stack locally
├── pom.xml                        # Maven parent POM
└── pnpm-workspace.yaml
```

- Services share only `platform-starter` and `contracts`. No service imports another service's code.
- `libs/contracts` is the single source for APIs and events. It generates Java stubs for the services and the TypeScript client for the frontends; a breaking change fails the contract tests in CI.
- Each service owns its database migrations in its own folder, matching one PostgreSQL database per service.
- CI workflows use path filters, so a change to `order-service/` builds and deploys only that service.
- `README.md` at the root is the entry point. It covers what the platform does, an architecture overview linking to this PRD, prerequisites (Java 25, Node, pnpm, Docker), `docker compose up` and Keycloak test users, how to run each test suite, where the nightly test reports live, and the folder map above. Each service folder has a short README with its API, events and environment variables.

## Non-functional requirements

| Area | Target (MVP) | Target (P3) |
| --- | --- | --- |
| Availability, checkout path | 99.5% monthly | 99.9% monthly |
| Checkout API latency | p95 < 800 ms | p95 < 400 ms |
| Catalog GraphQL latency | p95 < 300 ms | p95 < 150 ms (cached) |
| Throughput | 20 orders/s sustained | 200 orders/s, 1,000/s peak for 10 min |
| Order event to status page | < 5 s | < 2 s |
| Data loss | Zero accepted orders lost (RPO 0 for orders) | Same, across zone failure |
| Recovery | RTO 4 h | RTO 1 h, multi-zone |
| Security | OWASP ASVS level 1, all traffic TLS 1.2+ | ASVS level 2, yearly pen test |
| Privacy | GDPR: export and delete customer data on request | Same, automated within 30 days |
| Accessibility | Storefront meets WCAG 2.1 AA | Same, plus admin app |
| Browser support | Last 2 versions of Chrome, Edge, Firefox, Safari | Same |
| Test coverage | 70% lines on service code; contract tests on every API and event | 80%, plus chaos tests |
| AI agent response time | Not in MVP | Support reply p95 < 5 s |
| AI agent cost | Not in MVP | Daily budget per agent with alerts; kill switch per agent |

## Roadmap, metrics and risks

The platform ships in three phases over about 9 months. Each phase ends at a gate that has to pass before the next one starts.

```mermaid
%% Three phases over 9 months, each closed by a gate.
flowchart LR
    p1["<b>P1 · MVP</b> (weeks 1–10)<br/>Walking skeleton, all 9 techs<br/>Catalog, cart, checkout<br/>Kafka saga, gRPC stock reserve<br/>RabbitMQ pick jobs and emails<br/>One carrier via Logic Apps<br/>APIM edge, OIDC, AKS + Helm"]
    g1{{"Gate 1<br/>MVP acceptance criteria pass<br/>Decide on managed Kafka"}}
    p2["<b>P2 · Scale and resilience</b> (months 3–6)<br/>Search and faceted filters<br/>Multi-warehouse stock routing<br/>Cancel, refunds, SMS<br/>More carriers, saga retry UI<br/>Canary releases (Argo Rollouts)<br/>Event Grid for image uploads"]
    g2{{"Gate 2<br/>Two carriers live<br/>Refunds live"}}
    p3["<b>P3 · Partners and marketplace</b> (months 6–9)<br/>Partner API + developer portal<br/>Seller webhooks via Event Grid<br/>B2B order intake (Service Bus)<br/>ERP sync of orders, invoices<br/>Returns and split shipments<br/>Multi-zone, 99.9% availability"]
    g3{{"Gate 3<br/>P3 NFR targets met<br/>200 orders/s, p95 400 ms"}}
    p1 --> g1 --> p2 --> g2 --> p3 --> g3
```

The MVP proves every technology end to end. P2 makes it robust, and P3 opens the platform to sellers and partners.

P2 also adds the order exception and customer support agents; P3 adds the shopper, inventory and catalog enrichment agents (see AI agents).

### Success metrics

| Metric | MVP target | P3 target |
| --- | --- | --- |
| Orders completed with no manual step (except packing) | 95% | 99% |
| Oversold orders | 0 | 0 |
| Checkout conversion (cart → paid) | Baseline measured | +15% over baseline |
| Time from paid to label created | < 10 min | < 2 min |
| Orders stuck > 15 min | < 1% | < 0.1% |
| New carrier or partner onboarded | n/a | < 2 weeks, no core code change |
| Order exceptions resolved without a person | Not in MVP | 60% |
| Support tickets handled by the agent | Not in MVP | 40% |

### Risks

| Risk | Impact | Mitigation |
| --- | --- | --- |
| Nine technologies is a lot for a small team | MVP slips | Thin slice of each in the MVP; shared Spring Boot starter for security, tracing, outbox |
| Kafka and RabbitMQ overlap confuses the team | Wrong tool per use case | Written rule: Kafka = facts (events), RabbitMQ = commands (work) |
| Choreographed saga is hard to debug | Stuck orders | Saga state read model, end-to-end tracing, admin view of each step |
| Running Kafka and RabbitMQ on AKS is heavy ops | On-call load | Operators in the MVP; review moving to managed services at gate 1 |
| Azure cost grows with APIM and Logic Apps | Budget overrun | APIM Developer/Basic v2 tier in non-prod; budget alerts per resource group |
| Carrier sandbox differs from production | Label failures at launch | Contract tests against recorded responses; a feature flag per carrier |
| Prompt injection through customer messages | Agent takes an unwanted action | Narrow Keycloak scopes per agent; refunds, cancellations and stock changes need admin approval |
| Agent proposes a wrong fix | Wrong refund or cancelled order | Human approval; replay set of past incidents before each release; audit events |
| Model API cost grows faster than orders | Budget overrun | Cheaper model for routing; daily budget and kill switch per agent |

### Decisions

- This is a learning and portfolio project, not a product with real merchants. Cloud spend stays low: Kafka and RabbitMQ run on operators in AKS, and every external service runs in test or sandbox mode.
- Klarna is the payment provider, with BankID for payments from Swedish banks. PostNord is the first carrier.
- The admin app is one Vue app with role-based routes for admins and warehouse staff.

## Sources

Versions checked on 10 Dec 2026:

- [Spring Boot 4.2.0](https://spring.io/blog/2026/11/19/spring-boot-4-2-0-available-now/)
- [Spring gRPC](https://mvnrepository.com/artifact/org.springframework.grpc/spring-grpc)
- [Java LTS versions](https://www.happycoders.eu/java/java-lts-versions/)
- [Nuxt releases](https://versionlog.com/nuxt/)
- [Vite on npm](https://www.npmjs.com/package/vite?activeTab=versions)
- [Vue Router on npm](https://www.npmjs.com/package/vue-router)
- [Pinia on npm](https://www.npmjs.com/package/pinia)
- [Apollo Client on npm](https://www.npmjs.com/package/@apollo/client)
- [TypeScript 7 release](https://visualstudiomagazine.com/articles/2026/07/08/typescript-7-arrives-to-rock-vs-code-with-go-powered-speed.aspx)
- [PostgreSQL 19 release notes](https://www.postgresql.org/docs/release/19.0/)
- [Apache Kafka 4.4.0](https://kafka.apache.org/blog/2026/10/22/apache-kafka-4.4.0-release-announcement/)
- [Strimzi 1.2.0](https://strimzi.io/blog/2026/08/20/what-is-new-in-strimzi-1.2.0/)
- [RabbitMQ versions](https://versionlog.com/rabbitmq/)
- [Keycloak releases](https://github.com/keycloak/keycloak/releases)
- [Keycloak MFA-bypass disclosure](https://tldrdailynews.com/news/technology/technology/red-hat-discloses-unpatched-keycloak-flaw-allowing-mfa-bypass-s4zxrw1rwf)
- [AKS supported Kubernetes versions](https://learn.microsoft.com/en-us/azure/aks/supported-kubernetes-versions)
- [Argo CD releases](https://github.com/argoproj/argo-cd/releases)
- [KEDA releases](https://end-of-life.org/keda/)
- [OpenTelemetry Java agent](https://explorer.opentelemetry.io/java-agent)
- [Redis versions](https://whatsnew.fyi/product/redis/latest)
