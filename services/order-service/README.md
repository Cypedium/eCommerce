# order-service

Carts, checkout and orders, and the order saga's state. The shopper's cart lives in Redis and is priced from the catalog. Checkout reserves stock over gRPC and publishes `order.placed`. After that, events from payment and fulfillment move the order to "Shipped". Built on [platform-starter](../../libs/platform-starter/README.md). Decisions: [ADR 0004](../../docs/adr/0004-order-service-checkout.md).

## REST API

Contract: [libs/contracts/openapi/order-service.v1.yaml](../../libs/contracts/openapi/order-service.v1.yaml). Every endpoint needs a token; errors are RFC 7807 problem details.

| Endpoint | Who | Notes |
| --- | --- | --- |
| `GET /v1/cart` | `customer` | Lines with name, slug, current price and stock from catalog-service, in the order they were added. Products that left the catalog are not shown. |
| `POST /v1/cart/items` | `customer` | Adds to the quantity. 404 if the product is not in the catalog. 400 above 99 of one product or 50 products. |
| `PATCH /v1/cart/items/{productId}` | `customer` | Sets the quantity (1–99). 404 if the line is not in the cart. |
| `DELETE /v1/cart/items/{productId}` | `customer` | Removes the line. |
| `POST /v1/checkout` | `customer` | Needs an `Idempotency-Key` (UUID). Returns 201 with the order; the same key returns the same order. After a 409, use a new key. |
| `GET /v1/orders`, `GET /v1/orders/{orderId}` | `customer` | The caller's own orders only, newest first. Anyone else's order, and an ID that is not a UUID, is a 404. |
| `GET /v1/admin/orders?status=&from=&to=` | `admin` | All orders, newest first. `from` and `to` are calendar days in Swedish time, both inclusive. |
| `GET /v1/admin/orders/{orderId}` | `admin`, or a service token with scope `orders.read` | Any order. fulfillment-service reads lines and address here for pick jobs and labels ([ADR 0006](../../docs/adr/0006-fulfillment-service.md)). |

Order lists stop at the newest 200; the contract has no paging yet.

### Checkout

1. If the key already made an order for this shopper, that order is returned.
2. `returnUrl` must be on the storefront's origin (`STOREFRONT_ORIGINS`), otherwise the response is 400. The `orderId` query parameter is added to it.
3. The cart must not be empty (400). Products must still be in the catalog (409 with `unavailable: [productId]`).
4. inventory-service reserves every line or none. If stock is short, the response is 409 with `shortages: [{productId, requested, available}]` and the cart is kept. If an earlier attempt with the same key reserved stock but created no order, a retry uses that reservation. It gets a 409 if the reservation has ended or the cart has changed since.
5. The order is saved as `STOCK_RESERVED` together with `order.placed` (outbox). Then the cart is emptied. If that did not happen, a retry with the same key empties it, but only if it still holds exactly what was ordered.

If catalog-service or inventory-service does not answer, or the login server gives order-service no token for the call, checkout returns 503; retry with the same key. `nextAction` stays empty: payment-service opens the payment page asynchronously, and the storefront gets it from `GET /v1/payments/{orderId}` ([payment-service](../payment-service/README.md)).

### Statuses

`PLACED` → `STOCK_RESERVED` → `PAYMENT_CAPTURED` → `PACKED` → `SHIPPED`. The order can also end as `PAYMENT_FAILED`, or as `CANCELLED` (not enough stock, or payment not approved within 15 minutes). Stale and repeated events change nothing, and an ended order is never packed or shipped. Events on different topics can overtake each other, so `PACKED` and `SHIPPED` may skip steps: an order that is packed must have been paid. The overtaken event is then ignored, and its step is missing from the order's history.

## Events

| Direction | Topic | Effect | Contract |
| --- | --- | --- | --- |
| Publishes | `order.placed` | Starts payment authorization. No email or address. | [v1](../../libs/contracts/events/order.placed.v1.schema.json) |
| Consumes | `inventory.reservation-failed` | `CANCELLED` | [v1](../../libs/contracts/events/inventory.reservation-failed.v1.schema.json) |
| Consumes | `payment.authorized` | The order no longer times out. The status does not change. | [v1](../../libs/contracts/events/payment.authorized.v1.schema.json) |
| Consumes | `payment.captured` | `PAYMENT_CAPTURED` | [v1](../../libs/contracts/events/payment.captured.v1.schema.json) |
| Consumes | `payment.failed` | `PAYMENT_FAILED` (inventory-service releases the stock) | [v1](../../libs/contracts/events/payment.failed.v1.schema.json) |
| Consumes | `fulfillment.packed` | `PACKED` | [v1](../../libs/contracts/events/fulfillment.packed.v1.schema.json) |
| Consumes | `fulfillment.shipped` | `SHIPPED` with the tracking number; the tracking link is kept only if it is https | [v1](../../libs/contracts/events/fulfillment.shipped.v1.schema.json) |

Consumer group `order-service`. Duplicates are skipped by `event-id`. Malformed events, and events for unknown orders, are logged without their payload and skipped.

**Saga timeout:** every 30 s, orders still waiting for payment after 15 minutes are cancelled and their stock released over gRPC. Every pod runs the job; `for update skip locked` shares the work. Orders with an authorized payment (`payment_authorized_at`) are left alone, because payment-service always ends those with `payment.captured` or `payment.failed` ([ADR 0011](../../docs/adr/0011-payment-authorized-event.md)).

## Calls to other services

order-service uses its own client-credentials token (`order-service` client, scopes `catalog.read` and `inventory.reserve`), never the shopper's. The token and the HTTP client come from platform-starter's `ServiceToken` and `ServiceRestClients`; the token is cached until shortly before it expires.

| Service | Protocol | Used for | Timeout |
| --- | --- | --- | --- |
| catalog-service | GraphQL `productsByIds` | Names, prices and stock for the cart and checkout | 2 s connect, 3 s read |
| inventory-service | gRPC `ReserveStock`, `ReleaseStock` | Reserving stock at checkout; releasing it on timeout | 3 s deadline |

**Start-up warm-up.** Before order-service reports ready, `InventoryChannelWarmUp` fetches the service token and connects the gRPC channel to inventory-service (at most 5 s). A cold first `ReserveStock` otherwise spent its deadline on that, and on a busy machine the first checkout after a start failed with 503. If inventory-service is not reachable yet, order-service still starts and the channel is left idle, so the first checkout connects at once instead of waiting out a reconnect backoff. inventory-service loads the identity provider's signing keys at start-up for the same reason (platform-starter's `JwtDecoderWarmUp`).

`CheckoutWarmUp` also prepares checkout's database and Redis access before ready (at most 10 s). It runs the Idempotency-Key lookup for an order that does not exist, inserts a throwaway order and rolls the transaction back, and reads a cart that does not exist. It takes no order number and writes no outbox event, so it leaves no trace. Measured locally on a cold start: the first checkout went from 1.18 s to 0.70 s (the lookup from 446 ms to 10 ms), and the first cart change from about 3 s to 0.6 s, because Lettuce no longer opens the Redis connection inside a request. A step that fails is logged at INFO and left to the first request.

## Data

- **Redis:** one hash per shopper, `cart:<sub>`, expiring 30 days after the last change.
- **PostgreSQL** database `orders` (Flyway, [db/migration](src/main/resources/db/migration)): tables `orders`, `order_line` and `order_history`, plus the sequence for order numbers (`SO-100001` and up). The platform tables live in the `platform` schema.

The address and email are personal data. They are not logged and never put in events.

## Configuration

| Variable | Default | Meaning |
| --- | --- | --- |
| `PORT` | `8103` | REST port |
| `MANAGEMENT_PORT` | `9103` | Health probes without a token. Cluster-internal only. |
| `DB_HOST`, `POSTGRES_PORT` | `localhost`, `5432` | Database host and port |
| `POSTGRES_SERVICE_PASSWORD` | — | Password of the `orders` role |
| `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD` | `localhost`, `6379`, — | Redis |
| `REDIS_TIMEOUT` | `3s` | How long to wait for a Redis command |
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | Kafka |
| `OIDC_ISSUER_URI` | `http://localhost:8080/realms/shop` | Issuer of incoming tokens |
| `OIDC_TOKEN_URI` | Keycloak's token endpoint | Where order-service gets its own token |
| `OIDC_CLIENT_ID`, `OIDC_CLIENT_SECRET` | `order-service`, `KC_ORDER_SERVICE_CLIENT_SECRET` | Its client credentials. Read from the repo's `.env` locally, from Key Vault in Azure. |
| `CATALOG_GRAPHQL_URL` | `http://localhost:8101/graphql` | catalog-service |
| `INVENTORY_GRPC_TARGET` | `static://localhost:9202` | inventory-service |
| `STOREFRONT_ORIGINS` | `http://localhost:3000` | Comma-separated origins allowed in `returnUrl` |
| `CART_TTL`, `SAGA_TIMEOUT`, `SAGA_TIMEOUT_INTERVAL` | `30d`, `15m`, `30s` | Cart lifetime; how long an order may wait for payment; how often that is checked |

## Run locally

```bash
docker compose up -d --wait                                   # repo root
./mvnw -pl services/order-service spring-boot:run -Dspring-boot.run.profiles=local
```

catalog-service and inventory-service must run too; **All services** in IntelliJ starts all three. Call it with a customer's token from the `shop` realm, for example by signing in to the storefront.

Without payment-service, every order stays `STOCK_RESERVED` and is cancelled after 15 minutes.

## Tests

`./mvnw verify -pl services/order-service` (needs Docker). The 70% coverage gate counts our code only, not the generated gRPC stubs.

**`OrderServiceIT`** runs Postgres 19, Kafka 4.4 and Redis 8 via Testcontainers. `FakeDependencies` stands in for the identity provider's token endpoint, catalog-service (GraphQL over HTTP) and inventory-service (a real gRPC server). The fakes answer only order-service's service token. The test covers:

- 401 and 403 for every role
- the cart rules
- checkout, including idempotency, retries after a lost reservation answer, shortages, validation, open-redirect attempts, and catalog, inventory and login server outages
- the service token being reused
- order reads and the admin filters
- every saga event, including duplicate, stale, out-of-order and malformed ones
- the payment timeout
