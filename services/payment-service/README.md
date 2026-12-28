# payment-service

Payments for orders, through Klarna in test mode. When an order is placed, payment-service opens a Klarna payment page for it. It authorizes the payment once the shopper approves, and captures it as soon as the stock is reserved too. Card data never reaches our services: the shopper pays on Klarna's Hosted Payment Page (PCI SAQ A). Built on [platform-starter](../../libs/platform-starter/README.md). Decisions: [ADR 0005](../../docs/adr/0005-payment-service-klarna.md).

## REST API

Contract: [libs/contracts/openapi/payment-service.v1.yaml](../../libs/contracts/openapi/payment-service.v1.yaml). Errors are RFC 7807 problem details.

| Endpoint | Who | Notes |
| --- | --- | --- |
| `GET /v1/payments/{orderId}` | `customer` | The caller's own payment: status, amount, `failureReason`, and `nextAction` (`{type: redirect, url}`) while the shopper still has to pay. 404 until `order.placed` has been consumed, for anyone else's order, and for an ID that is not a UUID (was 400). |
| `POST /v1/webhooks/klarna/{paymentId}?token=` | Klarna | Status callback, the only endpoint without a token. The `token` is a per-payment secret in the URL; a wrong one, or a `paymentId` that is not a UUID, is a 404. The body is ignored: payment-service asks Klarna for the real status. Always 204 otherwise. |

**Paying after checkout:** checkout (order-service) answers at once. The storefront then polls `GET /v1/payments/{orderId}` until `nextAction` holds the payment page, usually within a second or two, and sends the shopper there. Afterwards Klarna sends the shopper back to the order's `returnUrl`.

### Statuses

`PENDING` → `AWAITING_SHOPPER` → `AUTHORIZED` → `CAPTURED`, or `FAILED` from any of the first three:

| Status | Meaning |
| --- | --- |
| `PENDING` | `order.placed` received; the Klarna session is being created. |
| `AWAITING_SHOPPER` | The payment page is ready (`nextAction`). |
| `AUTHORIZED` | The shopper approved and Klarna created an order; `payment.authorized` published. Waiting for `inventory.stock-reserved`. |
| `CAPTURED` | Money captured; `payment.captured` published. |
| `FAILED` | `failureReason`: `DECLINED`, `CANCELLED` (by the shopper), `EXPIRED` (not approved within 14 minutes of the order), `REJECTED` (Klarna's fraud check) or `ERROR` (Klarna refused the request; see [Klarna errors](#klarna-errors)). `payment.failed` is published. |

Capture needs both the authorization and the stock reservation, in either order. An authorized payment never expires. `payment.authorized` tells order-service and inventory-service to stop their 15-minute timers, however long the capture takes. The payment deadline is a minute shorter than those timers, so that the event arrives in time ([ADR 0011](../../docs/adr/0011-payment-authorized-event.md)). The authorization is committed before the capture starts, so a crash during capture leads to a repeated capture with the same idempotency key, never to a charged order that fails.

### Klarna errors

| Klarna answers | payment-service |
| --- | --- |
| 5xx, timeout, 401, 408, 429 | Tries again on the next sweep. A payment that is not authorized yet still expires after 14 minutes. |
| Other 4xx, before capture | Fails the payment as `ERROR`. |
| Other 4xx, on capture | Reads the Klarna order. Already captured: `CAPTURED`. Not captured: cancels it and fails as `ERROR`. No answer: stays `AUTHORIZED` and tries again. |

**Lost authorization answers.** The shopper's approval is stored (`authorization_token`) before Klarna is asked for the order. If Klarna's answer is lost, or the pod dies, the same request is sent again, and Klarna returns the order it already made. If the payment has expired by then, it fails at once and the sweep job cancels the unused Klarna order, however long Klarna is away. If Klarna refuses (its approvals last 60 minutes), "check it at the provider" is logged as an error and the search ends.

With wrong Klarna credentials, payments wait and "Klarna answered 401" is logged on every attempt.

## Events

| Direction | Topic | Effect | Contract |
| --- | --- | --- | --- |
| Consumes | `order.placed` | Creates the payment and opens the Klarna session | [v1](../../libs/contracts/events/order.placed.v1.schema.json) |
| Consumes | `inventory.stock-reserved` | Remembers that the stock is held; captures if already authorized | [v1](../../libs/contracts/events/inventory.stock-reserved.v1.schema.json) |
| Publishes | `payment.authorized` | order-service no longer times the order out; inventory-service keeps the reservation | [v1](../../libs/contracts/events/payment.authorized.v1.schema.json) |
| Publishes | `payment.captured` | order-service: `PAYMENT_CAPTURED`; inventory-service commits the reservation | [v1](../../libs/contracts/events/payment.captured.v1.schema.json) |
| Publishes | `payment.failed` | order-service: `PAYMENT_FAILED`; inventory-service releases the stock | [v1](../../libs/contracts/events/payment.failed.v1.schema.json) |

- Consumer group `payment-service`. Duplicates are skipped by `event-id`.
- `order.placed` must match its contract, and its total must equal the sum of its lines. Anything else is logged without its payload and skipped.
- Events go out through the transactional outbox. Klarna is called outside the transaction that records the event.
- The listeners never wait for Klarna. They record the event and hand the payment to a small worker pool (`PAYMENT_WORKERS`). If its queue (1,000 payments) is full, or the pod stops, the sweep job picks the payment up.

**Sweep job:** every 10 s, all payments that can still move are advanced, oldest first: a missing session is created, Klarna is asked for the page status, an overdue payment is failed. An authorization left behind by a failed payment is cancelled. That covers lost callbacks, Klarna outages and local runs, where Klarna cannot reach `localhost`. It handles a few payments at a time (`PAYMENT_SWEEP_WORKERS`), on threads of its own so that a long sweep never delays new orders. Every pod runs it; `for update skip locked` shares the work.

## Providers

| `PAYMENT_PROVIDER` | Used for | Needs |
| --- | --- | --- |
| `klarna` (default) | Kubernetes, and locally with a Klarna Playground account | `KLARNA_USERNAME`, `KLARNA_PASSWORD` (API credentials from the Playground merchant portal). Startup fails without them. |
| `simulator` (default in the `local` profile) | Local runs without Klarna credentials | Nothing. The payment page is `GET /v1/test-payments/{sessionId}` on payment-service itself, with **Approve** and **Decline** buttons. It needs no token and exists only with this provider. Never use it outside local runs. |

The Klarna adapter uses:

- the Payments API (`/payments/v1/sessions`, `/authorizations/{token}/order`)
- the Hosted Payment Page (`/hpp/v1/sessions`)
- Order Management (`/captures` with `Klarna-Idempotency-Key`, `/cancel`, and reading the order after a refused capture)

Order lines carry 25% Swedish VAT. Our order number and order ID go into `merchant_reference1` and `merchant_reference2`. Only Klarna's status code is logged, never a request or response body.

## Data

PostgreSQL database `payments` (Flyway, [db/migration](src/main/resources/db/migration)):

- `payment`: one per order
- `payment_line`: the order lines Klarna needs
- `reserved_order`: orders whose stock is held

The platform tables live in the `platform` schema. Payments store the shopper's `sub` but no name, email or address.

## Configuration

| Variable | Default | Meaning |
| --- | --- | --- |
| `PORT` | `8104` | REST port |
| `MANAGEMENT_PORT` | `9104` | Health probes without a token. Cluster-internal only. |
| `DB_HOST`, `POSTGRES_PORT` | `localhost`, `5432` | Database host and port |
| `POSTGRES_SERVICE_PASSWORD` | — | Password of the `payments` role |
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | Kafka |
| `OIDC_ISSUER_URI` | `http://localhost:8080/realms/shop` | Issuer of incoming tokens |
| `PAYMENT_PROVIDER` | `klarna` (`simulator` in the `local` profile) | See [Providers](#providers) |
| `PAYMENT_PUBLIC_URL` | `http://localhost:8104` | How the internet reaches payment-service. Klarna's status callback and the simulator page use it. |
| `KLARNA_BASE_URL` | `https://api.playground.klarna.com` | Klarna API. Stay on the Playground. |
| `KLARNA_USERNAME`, `KLARNA_PASSWORD` | — | Klarna API credentials. Read from the repo's `.env` locally, from Key Vault in Azure. |
| `PAYMENT_TIMEOUT`, `PAYMENT_SWEEP_INTERVAL` | `14m`, `10s` | How long after the order the shopper may approve the payment. Keep it at least a minute below order-service's `SAGA_TIMEOUT` and inventory-service's `RESERVATION_TTL`; how often the sweep runs |
| `PAYMENT_WORKERS`, `PAYMENT_SWEEP_WORKERS` | `4`, `2` | Threads per pod that call Klarna for new events and for the sweep. Each busy one holds a database connection, so keep their sum well below the pool size of 15. |

## Run locally

```bash
docker compose up -d --wait                                   # repo root
./mvnw -pl services/payment-service spring-boot:run -Dspring-boot.run.profiles=local
```

Together with catalog-service, inventory-service and order-service (**All services** in IntelliJ), a checkout goes through the whole saga up to `PAYMENT_CAPTURED`:

1. The storefront checks out through order-service.
2. `GET /v1/payments/{orderId}` returns the simulator page.
3. **Approve** sends the shopper back to the storefront.
4. The payment is `CAPTURED` and the stock reservation is committed.

To use the real Klarna Playground instead, put `PAYMENT_PROVIDER=klarna`, `KLARNA_USERNAME` and `KLARNA_PASSWORD` in the repo's `.env`. Without a public `PAYMENT_PUBLIC_URL`, Klarna's callbacks cannot arrive, and the sweep job notices the result within 10 s.

## Tests

`./mvnw verify -pl services/payment-service` (needs Docker). The 70% coverage gate applies.

- **`KlarnaPaymentIT`** runs Postgres 19 and Kafka 4.4 via Testcontainers, and `FakeKlarna` (a JDK HTTP server checking Basic auth) in place of Klarna. It covers:
  - the payment page and the order data sent to Klarna
  - capture once, whether the approval or the stock reservation comes first
  - the sweep without a callback, also behind 100 older open payments
  - `payment.authorized` once, before the capture, and never for a rejected or late approval
  - the callback secret
  - decline, cancel, fraud rejection, outages and refusals
  - authorizations with a lost answer: repeated, or cancelled after the deadline
  - a crash after capture, captures with a lost answer, and refused captures
  - expiry from the order's `placedAt`, including late approvals and late `order.placed` events
  - duplicate and malformed events
  - new orders while Klarna hangs
  - 401 and 403
- **`PaymentWorkersTest`** covers a full queue, the separate pools and a payment that fails.
- **`SimulatorPaymentIT`** approves and declines on the local test page.
