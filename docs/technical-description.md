# Technical description

How Aurell Goods works inside: its components, how they talk to each other, how an order moves through the saga, and how the system stays correct when parts fail. It is written for engineers who build or review the system. For what the project is and its versions, see [fullstack-description.md](fullstack-description.md). For decisions and their reasons, see the [ADRs](adr/). For each service's API and settings, see its README.

State as of 2026-12-23, phase P1 (MVP). Anything not built yet is marked **planned**.

## Contents

1. [System context](#1-system-context)
2. [Components](#2-components)
3. [Communication](#3-communication)
4. [The order saga](#4-the-order-saga)
5. [Reliability](#5-reliability)
6. [Security](#6-security)
7. [Data](#7-data)
8. [Contracts](#8-contracts)
9. [Shared platform code](#9-shared-platform-code)
10. [Frontends](#10-frontends)
11. [Testing](#11-testing)
12. [Running locally](#12-running-locally)
13. [Deployment (planned)](#13-deployment-planned)
14. [Known gaps](#14-known-gaps)

## 1. System context

```mermaid
flowchart LR
    SHOP([Shopper]) --> SF[storefront-web<br/>Nuxt SSR + BFF]
    STAFF([Admin / warehouse]) --> AW[admin-web<br/>Vue SPA]
    SF & AW -. OIDC .-> IDP[Keycloak locally<br/>Entra External ID in Azure]
    SF & AW --> GW[API gateway<br/>nginx locally, APIM planned]
    GW --> SVC[Spring Boot services]
    SVC <--> KAFKA[(Kafka)]
    SVC <--> RMQ[(RabbitMQ)]
    SVC --- PG[(PostgreSQL)]
    SVC --- REDIS[(Redis)]
    SVC <--> KLARNA[Klarna<br/>test mode]
    SVC -. planned .-> AZ[Logic Apps,<br/>PostNord sandbox]
```

An order goes from checkout to "Shipped" with one manual step, the warehouse's "packed" click. Klarna (payments) and PostNord (labels) are the only external systems. Both are used in test or sandbox mode only, and each has a local simulator so the whole flow runs on a laptop without credentials.

## 2. Components

| Component | Responsibility | Interface | Store | Ports (HTTP / mgmt / other) |
| --- | --- | --- | --- | --- |
| storefront-web | Shop UI, server-rendered; BFF that holds the shopper's tokens | Nuxt SSR | Server-side sessions | 3000 |
| admin-web | Admin and warehouse UI, role-based routes | Vue SPA | Tokens in memory | 5174 |
| gateway (nginx) | Local stand-in for APIM: routes by path to the services, answers CORS ([ADR 0010](adr/0010-local-api-gateway.md)) | HTTP | None | 8000 |
| mock-api | Stand-in for the gateway, the services and the identity provider, for frontend work without the Java services | REST, GraphQL | In memory | 4000 |
| catalog-service | Products, categories, prices, displayed stock | GraphQL | `catalog` | 8101 / 9101 |
| inventory-service | Stock and reservations | gRPC, admin REST | `inventory` | 8102 / 9102 / gRPC 9202 |
| order-service | Carts, checkout, orders, saga state | REST | `orders`, Redis | 8103 / 9103 |
| payment-service | Klarna payments, the shopper's pay link | REST, Klarna webhook | `payments` | 8104 / 9104 |
| fulfillment-service | Pick jobs, label requests, shipments | REST | `fulfillment` | 8105 / 9105 |
| notification-service | Order emails | Kafka and RabbitMQ consumer | `notifications` | 8106 / 9106 |
| integration-service | Shipping labels, at most one per order; Kafka → Azure bridge (**planned**) | RabbitMQ consumer | `integration` | 8107 / 9107 |

Each Java service is a Spring Boot 4.2 application on Java 25, built by the Maven parent in the repo root. Requests, scheduled jobs and listeners run on virtual threads (set by platform-starter). They share one library, [platform-starter](../libs/platform-starter/README.md) (§9). A service is a single deployable with its own database. There are no shared tables and no cross-service database reads (CLAUDE.md §4).

Inside a service the layers are the same everywhere: thin controllers or listeners, a service layer that owns transactions, Spring Data repositories, and records for DTOs and events.

## 3. Communication

### Rules

- **Synchronous calls only where a user is waiting.** These are REST, GraphQL, and the single gRPC call at checkout.
- **Everything after the order is placed is asynchronous.**
  - **Kafka carries facts**, named in the past tense (`order.placed`). Every saga topic is keyed by `orderId`, so one order's events stay in order.
  - **RabbitMQ carries commands and work items** (`fulfillment.pick`, `label.request`) that one consumer must carry out, with retries and a dead-letter queue.
- **Contracts first.** Every interface is defined in `libs/contracts` before the code (§8).

### Interactions

| From → to | Protocol | Credential | Purpose | Timeout |
| --- | --- | --- | --- | --- |
| Browser → storefront BFF | HTTPS | HttpOnly session cookie | All storefront traffic | — |
| Storefront BFF → services | REST, GraphQL | Shopper's access token for cart, checkout and orders; the BFF's own `catalog.read` token for every catalog read, so answers can be cached for 30 s and shared | Catalog, cart, checkout, orders | — |
| admin-web → services | REST, GraphQL | Admin or warehouse access token | Orders, products, stock, pick queue | — |
| order-service → catalog-service | GraphQL `productsByIds` | Client credentials, `catalog.read` | Names, prices and stock for cart and checkout | 2 s connect, 3 s read |
| order-service → inventory-service | gRPC `ReserveStock`, `ReleaseStock` | Client credentials, `inventory.reserve` | Reserve at checkout; release on timeout | 3 s deadline. The channel, token and inventory's signing keys are prepared at start-up, so a cold first call does not spend it |
| fulfillment-service → order-service | REST `GET /v1/admin/orders/{id}` | Client credentials, `orders.read` | Lines and shipping address for the pick job | 2 s connect, 5 s read |
| fulfillment-service → catalog-service | GraphQL `productsByIds` | Client credentials, `catalog.read` | SKUs | 2 s connect, 5 s read |
| notification-service → order-service | REST `GET /v1/admin/orders/{id}` | Client credentials, `orders.read` | Address, lines and total for the emails | 2 s connect, 5 s read |
| integration-service → carrier workflow | REST ([contract](../libs/contracts/openapi/carrier-workflow.v1.yaml)); simulated locally | Access signature in the URL | Book a label | 5 s connect, 30 s read |
| notification-service → mail server | SMTP (Mailpit locally) | None locally; login over STARTTLS in Azure | Order emails | 5 s connect, 10 s read |
| payment-service → Klarna | REST (Payments, HPP, Order Management) | Basic auth (Playground API key) | Session, authorization, capture, cancel | 3 s connect, 10 s read |
| Klarna → payment-service | REST webhook | Per-payment secret in the URL | "Status changed" nudge | — |
| Kubernetes → every service | HTTP, management port | None (cluster-internal port) | Liveness and readiness | — |

Locally, both frontends call the Java services through the nginx gateway on port 8000, or the mock API when the services are not running. After checkout, the storefront BFF reads the payment page from `GET /v1/payments/{orderId}`, because order-service's checkout answer has none ([ADR 0010](adr/0010-local-api-gateway.md)).

## 4. The order saga

The saga is **choreographed**: no orchestrator. Each service reacts to the facts it cares about and publishes its own.

### Happy path

```mermaid
sequenceDiagram
    autonumber
    actor S as Shopper
    participant O as order-service
    participant I as inventory-service
    participant P as payment-service
    participant K as Klarna
    participant F as fulfillment-service
    actor W as Warehouse
    participant C as integration-service<br/>(carrier)

    S->>O: POST /v1/checkout (Idempotency-Key)
    O->>I: gRPC ReserveStock (all or nothing)
    I-->>O: RESERVED
    O-->>S: 201 order STOCK_RESERVED
    O--)P: order.placed
    I--)P: inventory.stock-reserved
    P->>K: create payment + hosted page session
    S->>P: GET /v1/payments/{orderId} (poll)
    P-->>S: nextAction: Klarna page
    S->>K: pays on Klarna's page
    K--)P: status callback (or the 10 s sweep finds it)
    P->>K: authorize
    P--)O: payment.authorized → saga timeout stops
    P--)I: payment.authorized → reservation no longer expires
    P->>K: capture (idempotency key)
    P--)O: payment.captured → PAYMENT_CAPTURED
    P--)I: payment.captured → reservation COMMITTED
    P--)F: payment.captured
    F->>F: RabbitMQ fulfillment.pick → read order and SKUs → pick job OPEN
    W->>F: claim, then packed
    F--)O: fulfillment.packed → PACKED
    F->>C: RabbitMQ label.request
    C-->>F: RabbitMQ label.result (tracking number)
    F--)O: fulfillment.shipped → SHIPPED
    Note over S: notification-service emails the shopper<br/>on payment.captured and fulfillment.shipped
```

### Steps

| Step | Trigger | Producer | Consumers and effect |
| --- | --- | --- | --- |
| Checkout | `POST /v1/checkout` | order-service | Reserves stock over gRPC, stores the order as `STOCK_RESERVED`, publishes `order.placed` |
| Stock held | gRPC reserve | inventory-service | `inventory.stock-reserved` → payment-service may capture once authorized |
| Order placed | `order.placed` | order-service | payment-service creates the payment and the Klarna session |
| Approved | `payment.authorized` | payment-service | order-service and inventory-service stop their 15-minute timers |
| Paid | `payment.captured` | payment-service | order-service `PAYMENT_CAPTURED`; inventory commits the units; fulfillment-service queues the pick job; notification-service emails the confirmation |
| Picked | `fulfillment.pick` (RabbitMQ) | fulfillment-service | Its own worker opens the pick job |
| Packed | Warehouse click | fulfillment-service | `fulfillment.packed`: order-service `PACKED`; fulfillment-service queues `label.request` |
| Labelled | `label.result` (RabbitMQ) | integration-service | fulfillment-service stores the shipment and publishes `fulfillment.shipped` |
| Shipped | `fulfillment.shipped` | fulfillment-service | order-service `SHIPPED` with tracking; notification-service emails the tracking number |

Payment capture needs two independent inputs, the shopper's approval through Klarna and `inventory.stock-reserved` through Kafka. Whichever arrives second triggers the capture.

### Failure paths and compensation

| Situation | What happens |
| --- | --- |
| Not enough stock | Checkout answers 409 with the shortages; no order is stored. inventory-service stores the failed reservation, so a retry gets the same answer. |
| Payment declined, cancelled, rejected by fraud check, or refused by Klarna | `payment.failed` with a reason. inventory releases the units; order-service shows `PAYMENT_FAILED`. |
| Shopper never pays | Three timers end it: after 14 minutes the payment fails as `EXPIRED` (counted from the order's `placedAt`); after 15 minutes the order is `CANCELLED` and its stock released over gRPC, and the reservation expires in inventory-service. Whichever fires first wins; the others become no-ops because states only move forward. |
| Payment approved, but the capture is slow | `payment.authorized` has stopped the order's and the reservation's timers, so both wait until the payment is captured or fails ([ADR 0011](adr/0011-payment-authorized-event.md)). |
| Payment captured after the order was cancelled | inventory sells the units if they are still free, or logs an error without overselling. order-service and fulfillment-service log an error for an admin, and no pick job is opened and no confirmation is emailed. Refunds are P2. |
| Late or repeated events | Ignored. Each consumer checks the current state (forward-only) and skips event IDs it has seen. |
| Events that overtake each other (different topics) | order-service accepts `fulfillment.packed` and `fulfillment.shipped` even before `payment.captured`, since only paid orders are packed. The overtaken event is ignored when it arrives. |

### State machines

```mermaid
stateDiagram-v2
    direction LR
    [*] --> STOCK_RESERVED: checkout (PLACED recorded first)
    STOCK_RESERVED --> PAYMENT_CAPTURED: payment.captured
    STOCK_RESERVED --> PAYMENT_FAILED: payment.failed
    STOCK_RESERVED --> CANCELLED: 15 min without an authorized payment
    STOCK_RESERVED --> PACKED: fulfillment.packed (overtook the payment)
    STOCK_RESERVED --> SHIPPED: fulfillment.shipped (overtook the payment)
    PAYMENT_CAPTURED --> PACKED: fulfillment.packed
    PAYMENT_CAPTURED --> SHIPPED: fulfillment.shipped
    PACKED --> SHIPPED: fulfillment.shipped
```

| Aggregate (service) | States | Final |
| --- | --- | --- |
| Order (order-service) | `PLACED` → `STOCK_RESERVED` → `PAYMENT_CAPTURED` → `PACKED` → `SHIPPED` | `SHIPPED`, `PAYMENT_FAILED`, `CANCELLED` |
| Reservation (inventory) | `RESERVED` → `COMMITTED`, `RELEASED` or `EXPIRED`; `RELEASED`/`EXPIRED` → `COMMITTED` on a late capture | `COMMITTED`, `FAILED` |
| Payment (payment) | `PENDING` → `AWAITING_SHOPPER` → `AUTHORIZED` → `CAPTURED` | `CAPTURED`, `FAILED` |
| Pick job (fulfillment) | `OPEN` → `CLAIMED` → `PACKED`; then one shipment per order | `PACKED` |

## 5. Reliability

### No dual writes

A state change and the message it causes are committed together, or not at all.

- **Transactional outbox** ([ADR 0002](adr/0002-outbox-events-and-health-probes.md)).
  - `Outbox.publish` inserts the event in the caller's database transaction.
  - A relay in each service sends the rows to Kafka in insertion order, waits for the acknowledgement, then marks them published.
  - One pod per service relays at a time (`pg_try_advisory_xact_lock`), which keeps per-key order without coordination. Delivery is at least once.
- **Kafka to RabbitMQ** ([ADR 0006](adr/0006-fulfillment-service.md)).
  - fulfillment-service's listeners send the work item and wait for RabbitMQ's publisher confirm.
  - Only then is the event recorded as processed and the offset committed.
  - If RabbitMQ is down, the record is retried with exponential backoff and never skipped.

### Idempotency

At-least-once delivery means every receiver must tolerate duplicates:

| Where | Mechanism |
| --- | --- |
| Kafka consumers | `IdempotentConsumer.runOnce(consumer, eventId, …)` records the `event-id` header in the handler's transaction; a duplicate is skipped. |
| Checkout | The order ID is `UUID.nameUUIDFromBytes(sub + Idempotency-Key)`. A retry finds the same order, and a concurrent duplicate hits the primary key. |
| Stock reservation | inventory-service is idempotent by order ID and stores failures too. |
| Payment | One payment per order (unique `order_id`). Klarna capture carries `Klarna-Idempotency-Key: capture-<paymentId>`. |
| Pick job, shipment | Unique per order. RabbitMQ `message-id` is the order ID. |
| Shipping label | The booking is recorded before the carrier is asked, and never repeated while its outcome is unknown ([ADR 0014](adr/0014-integration-service-labels.md)). |
| Email | One delivery-log row per order and email type, written in the same transaction as the sending. Only a crash between sending and commit can send an email twice ([ADR 0013](adr/0013-notification-service.md)). |
| Warehouse clicks | Claim and packed are idempotent for the worker who holds the job. |

### Concurrency control

| Risk | Control |
| --- | --- |
| Two shoppers buy the last unit | Stock rows are locked in product-ID order (`SELECT … FOR UPDATE`, no deadlocks), and the database enforces `reserved ≤ on_hand`. |
| Callback, sweep and stock event advance one payment at once | Per-payment row lock (`FOR UPDATE SKIP LOCKED`). |
| Two workers claim one job | Pessimistic lock on the job row: one gets 200, the other 409. |
| Background jobs on several pods | `FOR UPDATE SKIP LOCKED` (saga timeout, reservation expiry, payment sweep); advisory lock (outbox relay). No leader election. |

### Retries, timers and dead letters

| Mechanism | Where | Schedule |
| --- | --- | --- |
| RabbitMQ work retries | fulfillment-service (`fulfillment.pick`, `label.result`), notification-service (`notify.email`), integration-service (`label.request`) | 3 attempts: wait 10 s, then 1 min (emails and labels: 1 min, then 10 min), then `<queue>.dlq`. Malformed or impossible items go to the DLQ at once. The wait is a per-message TTL on `<queue>.retry.<n>`, reached through the `work.retry` exchange ([amqp contracts](../libs/contracts/amqp/README.md)). |
| Kafka listener backoff ([ADR 0007](adr/0007-kafka-listener-retries.md)) | Every consuming service (platform-starter) | 1 s, doubling, at most 1 min apart, without limit. The records behind a failing one on the same partition wait, so per-order order is kept. Each failed attempt is logged as a warning with topic, partition, offset, key and cause. Listeners skip malformed events themselves and throw only for failures that can heal. |
| Payment sweep | payment-service | Every 10 s: open payments are advanced. Covers lost callbacks, Klarna outages and local runs. |
| Saga timeout | order-service | Every 30 s: orders unchanged for 15 min in `PLACED`/`STOCK_RESERVED` are cancelled, unless their payment is authorized |
| Reservation expiry | inventory-service | Every 30 s: reservations past `expires_at` (15 min; cleared when the payment is authorized) |
| Outbox relay | Every publishing service | Woken by each commit that wrote an event, so events leave at once; also polls every 500 ms to catch rows a wake-up missed (another pod held the lock, or a pod died before sending). Published rows are deleted after 7 days. |
| Processed event cleanup | Every service with a database | Hourly, in every pod: deletes idempotency records (`platform.processed_event`) older than 30 days, in batches. 30 days is longer than Kafka keeps a record (7 days), so no duplicate can arrive after its ID is gone. |

### What happens when something is down

| Down | Effect | Recovery |
| --- | --- | --- |
| catalog-service | Cart and checkout give 503; pick jobs wait for their retries | Retry checkout with the same key. A pick item reaches the DLQ after about 70 s. |
| inventory-service | Checkout gives 503; payment events queue up in Kafka | Consumers catch up on restart. Timed-out orders rely on inventory's own expiry. |
| order-service | No checkout; saga events queue up in Kafka | Catches up on restart. Pick items reach the DLQ after about 70 s, emails after about 11 min. |
| payment-service | `order.placed` waits; no pay link | Catches up on restart. Orders still time out at 15 min. |
| integration-service | Packed orders wait on `label.request` | Catches up on restart. A booking it died in needs a person (its README). |
| Carrier workflow | Packed orders wait | Retried after 1 min and 10 min, then the DLQ. If it may have booked a label, the DLQ at once. |
| Mail server | Emails wait; orders are not affected | Retried after 1 min and 10 min, then the DLQ |
| Klarna | 5xx and timeouts: the payment waits and the sweep retries until the deadline. 4xx: `FAILED` (`ERROR`). | Automatic, until the deadline |
| Kafka | Outbox rows accumulate; consumers pause | The relay sends the backlog in order |
| RabbitMQ | Packing still works (outbox); pick jobs, label requests and emails wait | The Kafka listeners of fulfillment-service and notification-service retry until RabbitMQ is back |
| A service's database | Its API calls fail; its Kafka listeners stop on the failing record and retry it | Resumes when the database is back; no event is skipped |
| A pod dies mid-work | Its transaction rolls back. Uncommitted Kafka records and unacknowledged RabbitMQ messages are redelivered. | Idempotency absorbs the duplicates |

The admin app warns about orders that have been packed but not shipped, or paid but missing from the pick queue, for 15 minutes ([admin-web README](../frontend/admin-web/README.md#stuck-orders)).

Dead-letter queues are replayed by hand, for example with **Move messages** in the RabbitMQ management UI. That needs the shovel plugins.

## 6. Security

### Identity and tokens

| Item | Local and CI | Azure |
| --- | --- | --- |
| Identity provider | Keycloak 26.8, realm `shop` ([shop-realm.json](../local/keycloak/shop-realm.json)) | Entra External ID (**planned**) |
| Roles | Flat `roles` claim: `customer`, `admin`, `warehouse` | Same claim shape |
| Audience | `shop-api` | `shop-api` |

Every Spring service is an OAuth2 resource server (platform-starter). It checks:

- the RS256 signature against the issuer's JWKS
- `iss`, `exp`/`nbf`, and that `aud` contains `shop-api`

Roles become `ROLE_<role>`, and `scope`/`scp` become `SCOPE_<scope>`. Endpoints check them with `@PreAuthorize`. A missing or invalid token gives 401, a wrong role 403, both as RFC 7807 problem details. Ownership is enforced in the service: a customer reads only orders and payments whose `customerId` is their `sub`, and anything else is a 404.

### Clients and flows

| Client | Type | Flow | Tokens carry |
| --- | --- | --- | --- |
| `storefront-web` | Confidential | Authorization Code + PKCE on the Nuxt server (BFF). The browser gets only an HttpOnly session cookie. Staff are sent on to admin-web (admins to `/orders`, warehouse staff to `/warehouse`) and get no shop session. Against local Keycloak it signs in without `offline_access`, which would leave only an offline session and end single sign-on to admin-web. | Shopper's roles. The BFF's own `catalog.read` token for all catalog reads. |
| `admin-web` | Public | Authorization Code + PKCE in the browser (`oidc-client-ts`), tokens in memory only. Warehouse staff return to the storefront after signing out (`storefrontUrl`), so Keycloak allows both apps as post-logout targets. | `admin` or `warehouse` |
| `order-service` | Confidential, service account only | Client credentials | `catalog.read`, `inventory.reserve` |
| `fulfillment-service` | Confidential, service account only | Client credentials | `orders.read`, `catalog.read` |
| `notification-service` | Confidential, service account only | Client credentials | `orders.read` |

Service tokens are cached by Spring Security's OAuth2 client and renewed shortly before expiry. A user's token is never forwarded to another service. gRPC carries the token in the `authorization` metadata, checked by a server interceptor. No client allows password grants, and Keycloak MFA is not relied on (unpatched CVE, CLAUDE.md §7).

### Exceptions to "every endpoint needs a token"

| Endpoint | Why | Protection |
| --- | --- | --- |
| `POST /v1/webhooks/klarna/{paymentId}` | Klarna cannot send our tokens | A 32-byte per-payment secret in the URL, compared in constant time. The body is ignored, and the real status is fetched from Klarna with our credentials ([ADR 0005](adr/0005-payment-service-klarna.md)). |
| `/v1/test-payments/**` | Local payment simulator page | Exists only with `PAYMENT_PROVIDER=simulator` (local profile) |
| `/actuator/health/**` on the management port | Kubernetes probes | Separate port, cluster-internal only. Health on the application port needs a token. |

### Personal data, payments and secrets

- **Personal data:**
  - Shipping address and email live only in `orders.orders` and `fulfillment.pick_job`, and travel only in `label.request` on RabbitMQ and in the emails to the shopper. notification-service reads them when it sends and stores neither.
  - They never appear in Kafka events or logs.
  - Logs carry IDs and exception class names, never payloads or tokens.
- **Payments (PCI SAQ A):** card data never reaches our services. The shopper pays on Klarna's hosted page. We send Klarna order lines and our order references only.
- **Secrets:**
  - Locally they live in the git-ignored root `.env`: database and RabbitMQ passwords, client secrets, Klarna credentials. Azure Key Vault through the CSI driver is **planned**.
  - Never in code, Helm values or logs.
- **Redirects:** `returnUrl` must be on an allowed storefront origin, so the payment page cannot become an open redirect. Tracking and label links are kept only if they are https.

## 7. Data

Each service owns one PostgreSQL database and role; a role can connect only to its own database. Flyway migrates each service's schema at startup, and Hibernate only validates it (`ddl-auto: validate`). The platform tables (`outbox`, `processed_event`) live in a separate `platform` schema with their own Flyway history.

| Database | Owner | Main tables | Notes |
| --- | --- | --- | --- |
| `catalog` | catalog-service | `product`, `category`, `product_category`, `product_image`, `product_attribute` | `stockAvailable` is a projection of `inventory.stock-changed` |
| `inventory` | inventory-service | `stock`, `reservation`, `reservation_line`, `reservation_shortage` | `0 ≤ reserved ≤ on_hand` enforced by the database |
| `orders` | order-service | `orders`, `order_line`, `order_history`, order-number sequence | Holds the shipping address and email |
| `payments` | payment-service | `payment`, `payment_line`, `reserved_order` | Stores the shopper's `sub`, no name or address |
| `fulfillment` | fulfillment-service | `pick_job`, `pick_job_line`, `shipment` | Copy of the shipping address for packing and labels |
| `notifications` | notification-service | `email_delivery` | Order ID, email type and time; no address |
| `integration` | integration-service | `label_booking` | Tracking number and links; no address |

**Redis** holds carts: one hash per shopper (`cart:<sub>`), expiring 30 days after the last change. Each change is a single atomic command. catalog-service does not use Redis today.

**Demo data:** the `local` profile seeds 130 products in catalog-service and their stock in inventory-service. Both seeds are generated from the mock API's seed.

**Migrations are immutable once applied.** A changed `V1` fails Flyway's checksum on any database that already ran it. Change the schema with a new version.

## 8. Contracts

Everything other services or the frontends depend on lives in [`libs/contracts`](../libs/contracts):

| Kind | Files | Used by |
| --- | --- | --- |
| GraphQL | `graphql/catalog.graphqls` | catalog-service serves it as-is (copied in at build time), storefront, order-service, fulfillment-service |
| gRPC | `grpc/inventory.v1.proto` | Stubs are generated at build time for inventory-service and order-service |
| OpenAPI 3.1 | `openapi/*.v1.yaml` (order, payment, fulfillment, inventory admin, common) | REST services, mock API, frontends |
| Kafka events | `events/*.v1.schema.json` (JSON Schema) | All producers and consumers ([README](../libs/contracts/events/README.md)) |
| RabbitMQ messages | `amqp/*.v1.schema.json` plus the topology | fulfillment-service, notification-service, integration-service ([README](../libs/contracts/amqp/README.md)) |

**Rules:**

- Change the contract first.
- Changes are backward compatible: add optional fields only, and consumers ignore unknown ones. A breaking change gets a `.v2` file or topic and a migration plan.
- Events are JSON until Avro and a schema registry are adopted (**planned**). Every Kafka record has the aggregate ID as key and the headers `event-id`, `event-type` and `occurred-at`.

## 9. Shared platform code

[platform-starter](../libs/platform-starter/README.md) is a Spring Boot auto-configuration every service depends on. It provides:

- **Security:** the OAuth2 resource server, JWT and role conversion, method security, and a stateless filter chain.
- **Public paths:** `platform.security.public-paths` for the rare endpoint that needs no token.
- **Errors:** RFC 7807 problem details through one `@RestControllerAdvice`. Validation errors list fields without echoing values, and unexpected errors return a fixed message.
- **Health:** probes on a separate management port, without a token.
- **Messaging (with JDBC, Flyway and Kafka on the classpath):** the outbox and its relay, `IdempotentConsumer`, `EventHeaders`, and the `platform` schema migrations.
- **Kafka listener retries (with Kafka on the classpath):** a `DefaultErrorHandler` with unlimited exponential backoff (`platform.kafka.retry.*`) that logs every failed attempt.
- **RabbitMQ work queues (with RabbitMQ on the classpath):** confirmed sending, retries through wait queues (`platform.work.retry-delays`) and dead-letter queues ([ADR 0006](adr/0006-fulfillment-service.md)).

Every bean backs off when a service defines its own.

## 10. Frontends

| Item | storefront-web | admin-web |
| --- | --- | --- |
| Framework | Nuxt 4 (SSR, Nitro server) | Vue 3 SPA built with Vite |
| Rendering | Catalog and product pages server-rendered with title, meta description and structured data. Targets: Lighthouse SEO ≥ 90 and WCAG 2.1 AA. | Client-side, role-based routes (admin pages, warehouse pick queue) |
| API access | Only from the Nitro server (BFF). GraphQL is called with `fetch`, not Apollo ([ADR 0001](adr/0001-mvp-frontend.md)). | From the browser with the in-memory token |
| Configuration | Runtime config (`NUXT_*` environment variables) | `/config.json` loaded at startup |
| Sign-in hand-off | Staff who sign in here go on to admin-web (`NUXT_ADMIN_WEB_URL`): admins to the orders, warehouse staff to the pick queue | Warehouse staff go back to the storefront after signing out (`storefrontUrl`) |
| State | Pinia | Pinia |
| Catalog reads | BFF cache per pod: fresh 30 s, stale up to 5 min while one call reloads it, failures never cached. List pages load product summaries, not whole products ([ADR 0008](adr/0008-storefront-bff-performance-and-validation.md)). | Uncached, always current |
| Request bodies | Parsed in the BFF with the shared rules before any service call; a broken rule gives `400` with a problem detail naming the field. The checkout form shows the same messages per field. | Checked by the services |
| Search | Client-side over the loaded products: search text built once per list, filter runs 150 ms after typing pauses | Not needed |

Both apps are in one pnpm workspace with `frontend/mock-api` and the shared package `@shop/shared`: types, money, order-status and date helpers, polling, the catalog GraphQL client with its named operations, and the request types and validation rules used by the browser, the BFF and the mock API. API base URLs are injected at runtime, never baked into the build. Sign-in flows step by step: [storefront](storefront-sign-in.md), [admin](admin-sign-in.md).

## 11. Testing

| Level | Tooling | What it covers |
| --- | --- | --- |
| Java integration | JUnit 6, Spring Boot test, Testcontainers (Postgres 19, Kafka 4.4, RabbitMQ 4.4, Redis 8) | Each service end to end through its real API, real database and real brokers |
| External providers | Fakes on a JDK HTTP server or a gRPC server: `FakeDependencies`, `FakeKlarna`, `FakeServices`, `FakeWorkflow` | Identity provider token endpoint, catalog, inventory, order-service, Klarna, the carrier workflow. Deterministic, no network. |
| Simulators | Payment simulator, carrier simulator | The local profiles, tested by their own ITs |
| Frontend | Vitest, @vue/test-utils, happy-dom | Logic modules and components; `pnpm lint` is a TypeScript 7 type check |
| End-to-end | Playwright, [tests/e2e](../tests/e2e/README.md) | A purchase that ships and a declined payment, in a browser against the whole local stack |
| Contract | `tests/contract` | **Planned** |

A test `JwtDecoder` issues tokens shaped like Keycloak's, and the platform's real role converter maps them, so every IT checks the 401 and 403 rules as well as behavior. The JaCoCo gate fails any module below 70% line coverage; generated gRPC stubs are excluded.

| Module | Tests | Line coverage |
| --- | --- | --- |
| platform-starter | 76 | 91% |
| catalog-service | 36 | 93% |
| inventory-service | 15 | 92% |
| order-service | 27 | 93% |
| payment-service | 12 | 92% |
| fulfillment-service | 19 | 94% |
| notification-service | 14 | 94% |
| integration-service | 32 | 97% |
| Frontend (4 packages) | 281 | 76–99% |

Commands: `./mvnw verify` (needs Docker), `./mvnw -T 1C verify` (services in parallel), `./mvnw verify -pl services/<name>`, `pnpm test`, `pnpm test:coverage`. Each module's integration tests share one set of containers from `libs/test-support`.

## 12. Running locally

`docker compose up -d --wait` starts the infrastructure. It reads secrets from `.env` and refuses to start without the required ones.

| Container | Address | Notes |
| --- | --- | --- |
| PostgreSQL 19 | `localhost:5432` (`POSTGRES_PORT`) | One database and role per service, created on first start |
| Kafka 4.4 (KRaft) | `localhost:9092` | Saga topics created by `local/kafka/create-topics.sh` |
| RabbitMQ 4.4 | `localhost:5672`, UI on 15672 | Services declare their own queues |
| Redis 8 | `localhost:6379` | Password from `.env` |
| Mailpit 1.35 | http://localhost:8025, SMTP on 1025 | Shows every email sent; nothing leaves the machine |
| Keycloak 26.8 | http://localhost:8080 | Realm imported on first start only; later realm changes need the admin console, `kcadm.sh`, or `docker compose down -v` |
| Gateway (nginx 1.30) | http://localhost:8000 | Routes `/v1/*` and `/catalog/graphql` to the services on the host; the frontends' API base URL |

Run the Java services with the `local` profile, either `./mvnw -pl services/<name> spring-boot:run -Dspring-boot.run.profiles=local` or **All services** in IntelliJ. The `local` profile:

- loads the demo catalog and stock
- uses the payment simulator unless `PAYMENT_PROVIDER=klarna` and Klarna credentials are set
- books simulated labels (integration-service)
- turns DevTools live-reload off

With all seven services running, an order reaches "Shipped" in a few seconds after the "packed" click.

## 13. Deployment (planned)

Except for CI, nothing below is built yet; it is pinned in [CLAUDE.md](../CLAUDE.md) §2 and the PRD.

| Concern | Plan |
| --- | --- |
| Runtime | One container image per service on AKS (Kubernetes 1.37), Helm 4 charts in `deploy/`, Argo CD 3.6 for GitOps |
| Messaging | Kafka through Strimzi 1.2 (KRaft); RabbitMQ through its cluster operator; KEDA 2.21 scales consumers on queue length |
| Edge | Azure API Management validates JWTs and routes to the services. The services check the token again. |
| Identity and secrets | Entra External ID; Azure Key Vault through the CSI driver |
| Data | Azure Database for PostgreSQL Flexible Server (version 19, or 18 if 19 is not offered) |
| Integration | integration-service bridges Kafka to Service Bus and Event Grid; Logic Apps (Standard) call the PostNord sandbox |
| Observability | OpenTelemetry Java agent on every image; Prometheus, Grafana and Azure Monitor |
| CI | GitHub Actions. Build, tests, type check and the end-to-end test already run on every pull request ([ci.yml](../.github/workflows/ci.yml)); the image scan is still to come. |

MVP targets still to be measured with load tests:

- p95 checkout under 800 ms at 20 orders/s
- p95 catalog GraphQL under 300 ms
- stock released within 30 s of a payment failure
- no lost orders when any one pod is killed

## 14. Known gaps

| Gap | Impact | Plan |
| --- | --- | --- |
| No PostNord workflow yet | integration-service simulates the labels locally and cannot run elsewhere | Next: a Logic App and the PostNord sandbox |
| Stuck orders are shown only in the admin app, without the exact cause. Nothing shows unsent emails. | Nobody is told unless the app is open | Alerts on stuck orders and dead-letter queues, with the observability stack |
| No Kafka → Service Bus/Event Grid bridge | None: nothing reads it yet | P2–P3 |
| Emails sent only to Mailpit so far; bounces are not noticed | A real mail server's settings are untested | Azure Communication Services over SMTP, with the Azure deployment |
| Klarna adapter not run against the real Playground | Only tested against `FakeKlarna` | Run once credentials exist |
| No refunds | Payments captured after a cancellation need an admin | P2 |
| Dead-letter replay is manual | An operator moves messages back | Enable the shovel plugins or add tooling |
| A Kafka record that always fails (a bug, not an outage) blocks its partition | Later events for the orders on that partition wait; the warning repeats every minute | Fix and redeploy. A dead-letter topic is possible later, but skipping a saga event would strand the order. |
| One outbox relay per service at a time | Throughput limited to one pod's sending rate (ample for 20 orders/s) | Revisit if needed |
| JSON events, no schema registry | Compatibility is checked by review, not by tooling | Avro and a registry; contract tests |
| Order and pick-job lists stop at 200 items; the frontends still read the catalog with the capped `products` | Older orders and jobs beyond 200 are not shown | Page them with a cursor and a `Link` header ([ADR 0009](adr/0009-cursor-paging.md)); move the frontends to `productPage` |
| No Docker images, Helm, AKS or observability yet | Everything is verified locally | Later in P1 |

## References

- Decisions:
  - [ADR 0001: frontend](adr/0001-mvp-frontend.md)
  - [0002: outbox, events, probes](adr/0002-outbox-events-and-health-probes.md)
  - [0003: reservations](adr/0003-inventory-reservations.md)
  - [0004: checkout](adr/0004-order-service-checkout.md)
  - [0005: payments](adr/0005-payment-service-klarna.md)
  - [0006: fulfillment](adr/0006-fulfillment-service.md)
  - [0007: Kafka listener retries](adr/0007-kafka-listener-retries.md)
  - [0008: storefront BFF caching, validation, photos](adr/0008-storefront-bff-performance-and-validation.md)
  - [0009: cursor paging](adr/0009-cursor-paging.md)
  - [0010: local gateway](adr/0010-local-api-gateway.md)
  - [0011: payment.authorized](adr/0011-payment-authorized-event.md)
  - [0012: catalog read access](adr/0012-catalog-reads-need-only-a-token.md)
  - [0013: order emails](adr/0013-notification-service.md)
  - [0014: shipping labels](adr/0014-integration-service-labels.md)
- Service READMEs:
  - [catalog](../services/catalog-service/README.md)
  - [inventory](../services/inventory-service/README.md)
  - [order](../services/order-service/README.md)
  - [payment](../services/payment-service/README.md)
  - [fulfillment](../services/fulfillment-service/README.md)
  - [notification](../services/notification-service/README.md)
  - [integration](../services/integration-service/README.md)
  - [platform-starter](../libs/platform-starter/README.md)
- Overview and versions: [fullstack-description.md](fullstack-description.md). Rules: [CLAUDE.md](../CLAUDE.md). Requirements: [PRD](../PRD%20E-commerce%20order%20fulfillment%20platform.md).
