# fulfillment-service

Pick jobs for the warehouse, shipping labels and shipments. When a payment is captured, fulfillment-service opens a pick-and-pack job with the order's lines, SKUs and shipping address. A warehouse worker claims the job and marks it packed. fulfillment-service then asks for a shipping label, and when the tracking number comes back it publishes `fulfillment.shipped`. Built on [platform-starter](../../libs/platform-starter/README.md). Decisions: [ADR 0006](../../docs/adr/0006-fulfillment-service.md).

## REST API

Contract: [libs/contracts/openapi/fulfillment-service.v1.yaml](../../libs/contracts/openapi/fulfillment-service.v1.yaml). Every endpoint needs a token; errors are RFC 7807 problem details. The worker is the token's `sub`.

| Endpoint | Who | Notes |
| --- | --- | --- |
| `GET /v1/pick-jobs` | `warehouse`, `admin` | Jobs that are `OPEN` or `CLAIMED`, oldest first, at most 200 |
| `POST /v1/pick-jobs/{jobId}/claim` | `warehouse` | `OPEN` → `CLAIMED` by the caller. Claiming your own job again returns it. 409 if someone else holds it or it is packed. |
| `POST /v1/pick-jobs/{jobId}/release` | `warehouse`, `admin` | `CLAIMED` → `OPEN`, so another worker can claim it. A worker can release only their own job, an admin any. Releasing an open job returns it. 409 if another worker holds it or it is packed. |
| `POST /v1/pick-jobs/{jobId}/packed` | `warehouse` | `CLAIMED` by the caller → `PACKED`, and `fulfillment.packed` is published. Packing a packed job again returns it and publishes nothing. 409 if the caller has not claimed it. |

Unknown job IDs, and IDs that are not UUIDs, give 404; the role is checked first, so a wrong role is always 403. Claims are serialized by a row lock, so two workers clicking at once get one 200 and one 409.

## Flow

| Step | Trigger | What happens |
| --- | --- | --- |
| 1 | Kafka `payment.captured` | A `fulfillment.pick` work item is queued on RabbitMQ. |
| 2 | RabbitMQ `fulfillment.pick` | The order (lines, address) is read from order-service and the SKUs from catalog-service. The pick job opens as `OPEN`. |
| 3 | Warehouse UI | Claim, then packed. `fulfillment.packed` goes out through the outbox. |
| 4 | Kafka `fulfillment.packed` (its own event) | A `label.request` is queued on RabbitMQ for the carrier, with the address and `reply-to: label.result`. |
| 5 | RabbitMQ `label.result` | The shipment (carrier, tracking number, links) is stored and `fulfillment.shipped` goes out through the outbox. |

- Steps 1 and 4 count an event as processed only once RabbitMQ has confirmed the work item. If RabbitMQ is down, the Kafka record is retried with backoff (1 s, doubling, at most 1 min apart) and never skipped. The backoff comes from platform-starter ([ADR 0007](../../docs/adr/0007-kafka-listener-retries.md)).
- A message that no queue received does not count as confirmed. If a queue or exchange was deleted, the service declares its queues again and resends the item. If that fails too, the item is retried like any other failure. Messages that were in a deleted queue are gone.
- A paid order that order-service already shows as `CANCELLED` or `PAYMENT_FAILED` gets no pick job. The case is logged as an error for an admin to refund (refunds are P2).
- Each order has at most one pick job and one shipment. Duplicate events and messages change nothing.

## Messaging

| Direction | Name | Contract |
| --- | --- | --- |
| Consumes (Kafka) | `payment.captured` | [v1](../../libs/contracts/events/payment.captured.v1.schema.json) |
| Publishes and consumes (Kafka) | `fulfillment.packed` | [v1](../../libs/contracts/events/fulfillment.packed.v1.schema.json) |
| Publishes (Kafka) | `fulfillment.shipped` | [v1](../../libs/contracts/events/fulfillment.shipped.v1.schema.json) |
| Sends and consumes (RabbitMQ) | `fulfillment.pick` | [v1](../../libs/contracts/amqp/fulfillment.pick.v1.schema.json) |
| Sends (RabbitMQ) | `label.request` | [v1](../../libs/contracts/amqp/label.request.v1.schema.json) |
| Consumes (RabbitMQ) | `label.result` | [v1](../../libs/contracts/amqp/label.result.v1.schema.json) |

- Kafka consumer group `fulfillment-service`. Malformed events are logged without their payload and skipped.
- **Retries:** a RabbitMQ work item that fails is retried twice, after 10 s and then 1 min, and then moved to `<queue>.dlq` (CLAUDE.md §6). An item that can never succeed goes to the dead-letter queue at once: a malformed message, an order order-service does not know, or a result for an order that is not packed. The topology is described in [libs/contracts/amqp](../../libs/contracts/amqp/README.md).
- **Dead letters** stay until an operator moves them back, for example with **Move messages** in the RabbitMQ management UI (http://localhost:15672). That button needs the `rabbitmq_shovel` and `rabbitmq_shovel_management` plugins. Their `x-failure` header names the exception, never the content. An item that is moved back gets all three attempts again.

## Carrier

The PRD's carrier flow puts `label.request` on RabbitMQ for integration-service, which books the label through a Logic App and the PostNord sandbox. integration-service does not exist yet. Until then, the **carrier simulator** (`CARRIER_SIMULATOR`, on in the `local` profile only) answers every request with a made-up PostNord-style tracking number such as `PN123456789SE` and no tracking link. When integration-service arrives, the simulator is switched off and nothing else changes.

## Calls to other services

fulfillment-service uses its own client-credentials token (`fulfillment-service` client, scopes `orders.read` and `catalog.read`), cached until shortly before it expires. The token and the HTTP clients come from platform-starter's `ServiceToken` and `ServiceRestClients`; the 5 s read timeout is `platform.service-client.read-timeout` in `application.yml`.

| Service | Call | Used for | Timeout |
| --- | --- | --- | --- |
| order-service | `GET /v1/admin/orders/{orderId}` (allowed for scope `orders.read`) | Lines, order number, status and shipping address | 2 s connect, 5 s read |
| catalog-service | GraphQL `productsByIds { id sku }` | SKUs. A product that left the catalog gets an empty SKU. | 2 s connect, 5 s read |

## Data

PostgreSQL database `fulfillment` (Flyway, [db/migration](src/main/resources/db/migration)):

- `pick_job`: one per order, with the shipping address
- `pick_job_line`
- `shipment`: one per order

The platform tables live in the `platform` schema. The address is personal data. It is shown to the warehouse and sent to the carrier, and is never logged or put in a Kafka event.

## Configuration

| Variable | Default | Meaning |
| --- | --- | --- |
| `PORT` | `8105` | REST port |
| `MANAGEMENT_PORT` | `9105` | Health probes without a token. Cluster-internal only. |
| `DB_HOST`, `POSTGRES_PORT` | `localhost`, `5432` | Database host and port |
| `POSTGRES_SERVICE_PASSWORD` | — | Password of the `fulfillment` role |
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | Kafka |
| `RABBITMQ_HOST`, `RABBITMQ_PORT` | `localhost`, `5672` | RabbitMQ |
| `RABBITMQ_USER`, `RABBITMQ_PASSWORD` | `shop`, — | RabbitMQ login, from the repo's `.env` locally |
| `OIDC_ISSUER_URI` | `http://localhost:8080/realms/shop` | Issuer of incoming tokens |
| `OIDC_TOKEN_URI` | Keycloak's token endpoint | Where fulfillment-service gets its own token |
| `OIDC_CLIENT_ID`, `OIDC_CLIENT_SECRET` | `fulfillment-service`, `KC_FULFILLMENT_SERVICE_CLIENT_SECRET` | Its client credentials. Read from the repo's `.env` locally, from Key Vault in Azure. |
| `ORDER_SERVICE_URL` | `http://localhost:8103` | order-service |
| `CATALOG_GRAPHQL_URL` | `http://localhost:8101/graphql` | catalog-service |
| `WORK_RETRY_DELAYS` | `10s,1m` | Waits before the second and third attempt of a RabbitMQ work item |
| `CARRIER_SIMULATOR` | `true` in the `local` profile, otherwise off | See [Carrier](#carrier) |

## Run locally

```bash
docker compose up -d --wait                                   # repo root
./mvnw -pl services/fulfillment-service spring-boot:run -Dspring-boot.run.profiles=local
```

With catalog-service, inventory-service, order-service and payment-service running too (**All services** in IntelliJ), a checkout goes all the way to `SHIPPED`:

1. Pay on the payment simulator page.
2. Sign in to the warehouse app (or call the API) as `warehouse`.
3. Claim the job, then mark it packed.
4. The simulated label arrives about a second later.

A Keycloak realm that predates the `fulfillment-service` client needs it and the `orders.read` scope added (admin console or `kcadm.sh`), or a reset with `docker compose down -v`. `KC_FULFILLMENT_SERVICE_CLIENT_SECRET` must be set in `.env`.

## Tests

`./mvnw verify -pl services/fulfillment-service` (needs Docker). The 70% coverage gate applies.

- **`FulfillmentServiceIT`** runs Postgres 19, Kafka 4.4 and RabbitMQ 4.4 via Testcontainers. `FakeServices` (a JDK HTTP server) stands in for the token endpoint, order-service and catalog-service. It covers:
  - 401 and 403
  - one pick job per order, with SKUs and the address
  - retries after an order-service outage, and the dead-letter queue when it stays down
  - malformed and unknown work
  - cancelled orders
  - claim and pack rules, including two workers claiming at once
  - the `label.request` content
  - `label.result` to `fulfillment.shipped`, once, with unsafe links dropped
- **`CarrierSimulatorIT`** takes an order from `payment.captured` to `fulfillment.shipped` through the simulator.
