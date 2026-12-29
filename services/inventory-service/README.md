# inventory-service

Stock levels and reservations. At checkout, order-service reserves stock over gRPC. Payment events then turn the reservation into a sale or give the units back. Every change in available stock is published so catalog-service can show it. Built on [platform-starter](../../libs/platform-starter/README.md).

## gRPC API (checkout path)

Contract: [libs/contracts/grpc/inventory.v1.proto](../../libs/contracts/grpc/inventory.v1.proto). The build generates the stubs from it, so there is no second copy to drift. Port `9202`, plaintext inside the cluster.

| RPC | Notes |
| --- | --- |
| `ReserveStock(order_id, lines)` | All or nothing. Returns `RESERVED` with `reservation_id` and `expires_at` (15 min; empty once payment is authorized), or `INSUFFICIENT_STOCK` with a `shortages` list. Duplicate product lines are added together. |
| `ReleaseStock(order_id, reason)` | Gives a `RESERVED` order's units back. `released: false` if there is nothing to release (unknown, already released, expired or sold). |

- **Auth:** a client-credentials JWT in the `authorization` metadata (`Bearer …`), with scope `inventory.reserve`.
  - No token or an invalid token gives `UNAUTHENTICATED`.
  - A token without the scope gives `PERMISSION_DENIED`.
  - The scope applies to every service on the port, including gRPC reflection and health.
- **Idempotent by `order_id`:** a retried `ReserveStock` returns the first answer, `RESERVED` or `INSUFFICIENT_STOCK`, with the same `reservation_id`. It does not check stock again. While the reservation is active, a retry gives it a full 15 minutes again, unless its payment is authorized: then it does not expire.
- **`FAILED_PRECONDITION`** if the order ID was used with other lines, or its reservation has expired, been released or been paid. Nothing is reserved. order-service then needs a new order ID.
- **Validation:** `INVALID_ARGUMENT` for blank IDs or IDs over 64 characters, more than 100 lines, a quantity outside 1–999, or a reason over 200 characters.
- **Concurrency:** stock rows are locked in product-ID order (`SELECT … FOR UPDATE`), so two shoppers buying the last unit cannot both get it, and concurrent orders cannot deadlock. The expiry job releases one reservation per transaction for the same reason.

## Admin REST API

Contract: [libs/contracts/openapi/inventory-admin.v1.yaml](../../libs/contracts/openapi/inventory-admin.v1.yaml).

| Endpoint | Who | Notes |
| --- | --- | --- |
| `GET /v1/admin/stock/{productId}` | `admin` | Returns `{productId, onHand, reserved, available}`. All quantities are 0 if the stock was never set. |
| `PUT /v1/admin/stock/{productId}` with `{"onHand": n, "expectedOnHand": m}` | `admin` | Sets the units on hand and creates the row if missing. Returns the new level and always publishes it, so saving the same number repairs a wrong level in the catalog. `expectedOnHand` is optional: the value the admin saw before counting. |

Errors are RFC 7807 problem details:

- `400`: `onHand` missing, `onHand` or `expectedOnHand` outside 0–1,000,000, or a malformed product ID.
- `401`: no valid token.
- `403`: not an admin.
- `409`: `onHand` below the units already reserved, or `expectedOnHand` is no longer the current value (units were sold, or another admin saved). Nothing is saved.

## Reservations

| Status | Meaning | Next |
| --- | --- | --- |
| `RESERVED` | Units held for the order until `expires_at`. After `payment.authorized` it is empty, and the units are held until the payment is captured or fails ([ADR 0011](../../docs/adr/0011-payment-authorized-event.md)). | `COMMITTED`, `RELEASED` or `EXPIRED` |
| `FAILED` | Not enough stock; kept so a retry gets the same answer | final |
| `RELEASED` | `ReleaseStock` or `payment.failed` | `COMMITTED` (late capture) |
| `EXPIRED` | Payment not authorized within 15 minutes. A job checks every 30 s (`for update skip locked`, so several pods can run it). | `COMMITTED` (late capture) |
| `COMMITTED` | Paid; the units are sold and leave `on_hand` | final |

A payment captured after the reservation was released or expired still sells the units if they are available. If they are gone, the service logs an error for an admin and does not oversell.

## Events

The service publishes through the platform outbox in the same transaction as the stock change:

| Direction | Topic | Key | Contract |
| --- | --- | --- | --- |
| Publishes | `inventory.stock-changed` | `productId` | [v1](../../libs/contracts/events/inventory.stock-changed.v1.schema.json): new `available` after every reserve, release, late sale or admin save, even if the save did not change it |
| Publishes | `inventory.stock-reserved` | `orderId` | [v1](../../libs/contracts/events/inventory.stock-reserved.v1.schema.json): triggers payment capture |
| Publishes | `inventory.reservation-failed` | `orderId` | [v1](../../libs/contracts/events/inventory.reservation-failed.v1.schema.json): with the shortages; the order is cancelled |
| Consumes | `payment.authorized` (group `inventory-service`) | `orderId` | [v1](../../libs/contracts/events/payment.authorized.v1.schema.json): the reservation no longer expires |
| Consumes | `payment.captured` (group `inventory-service`) | `orderId` | [v1](../../libs/contracts/events/payment.captured.v1.schema.json): commits the reservation |
| Consumes | `payment.failed` (group `inventory-service`) | `orderId` | [v1](../../libs/contracts/events/payment.failed.v1.schema.json): releases the reservation (saga compensation) |

- **Duplicates** are skipped by `event-id` (platform `IdempotentConsumer`).
- **Malformed events** are logged without their payload and skipped.
- **`occurred-at` of `inventory.stock-changed`** is the stock row's `updated_at`, which increases with every change even if the pods' clocks differ. catalog-service uses it to keep the newest level.

## Data

PostgreSQL database `inventory` (Flyway, [db/migration](src/main/resources/db/migration)), with tables `stock`, `reservation`, `reservation_line` and `reservation_shortage`. The database enforces `0 ≤ reserved ≤ on_hand`. The platform tables live in the `platform` schema.

The **`local` profile** also loads demo stock for the 130 demo products (3,570 units), matching the catalog seed. It comes from [db/seed/R__demo_stock.sql](src/main/resources/db/seed/R__demo_stock.sql), which `node services/inventory-service/scripts/generate-seed.ts` generates from the mock API's seed. Never enable it outside local development.

## Configuration

| Variable | Default | Meaning |
| --- | --- | --- |
| `PORT` | `8102` | Admin REST port |
| `GRPC_PORT` | `9202` | gRPC port |
| `MANAGEMENT_PORT` | `9102` | Health probes (`/actuator/health/liveness`, `/readiness`) without a token. Cluster-internal only. |
| `DB_HOST`, `POSTGRES_PORT` | `localhost`, `5432` | Database host and port |
| `POSTGRES_SERVICE_PASSWORD` | — | Password of the `inventory` role. Read from the repo's `.env` locally, from Key Vault in Azure. |
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | Kafka |
| `OIDC_ISSUER_URI` | `http://localhost:8080/realms/shop` | Token issuer (Keycloak locally, Entra External ID in Azure) |
| `RESERVATION_TTL` | `15m` | How long a reservation holds stock |
| `RESERVATION_EXPIRY_INTERVAL` | `30s` | How often expired reservations are released |

## Run locally

```bash
docker compose up -d --wait                                   # repo root
./mvnw -pl services/inventory-service spring-boot:run -Dspring-boot.run.profiles=local
```

DevTools restarts the service when its classes change, as in catalog-service.

The admin endpoint works with an admin user's token from the `shop` realm. For gRPC, the realm's `order-service` client has the `inventory.reserve` scope.

## Tests

`./mvnw verify -pl services/inventory-service` (needs Docker). The 70% coverage gate counts our code only, not the generated gRPC stubs.

**`InventoryServiceIT`** runs Postgres 19 and Kafka 4.4 via Testcontainers, with the real migrations. Hibernate validates the mapping at startup. The test calls gRPC over a real channel and the admin API over HTTP, and checks:

- token and scope rules for gRPC and REST
- all-or-nothing reservations and idempotent retries, including renewed, ended and changed reservations
- eight shoppers racing for the last unit
- release and expiry
- `payment.authorized`, `payment.captured` and `payment.failed` from Kafka, including late, duplicate and malformed events
- the events in the outbox
