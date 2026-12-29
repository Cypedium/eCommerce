# integration-service

Books a shipping label for each packed order, at most one per order. It has no API. Built on [platform-starter](../../libs/platform-starter/README.md). Decisions: [ADR 0014](../../docs/adr/0014-integration-service-labels.md).

## Flow

1. fulfillment-service puts `label.request` on RabbitMQ when an order is packed.
2. integration-service records that a booking has started, then asks the carrier.
3. It stores the tracking number and answers on `label.result`. fulfillment-service then publishes `fulfillment.shipped`.

| Carrier's answer | What happens |
| --- | --- |
| Booked | `label.result` is sent. A repeated request gets the same label again. |
| Nothing booked, temporary (cannot connect, 503, most 4xx) | Retried after 1 min and then 10 min, then moved to `label.request.dlq` |
| Nothing booked, refused (400, 422) | `label.request.dlq` at once |
| Unknown (no answer in 30 s, any other error, or the service died meanwhile) | `label.request.dlq` at once, and no new booking until a person has checked |

## Carrier

`CARRIER_MODE` chooses who books the labels:

- **`simulator`** (default in the `local` profile): a made-up tracking number such as `PN123456789SE`, no links.
- **`workflow`** (default otherwise): an HTTP call to `CARRIER_WORKFLOW_URL`, as described in [carrier-workflow.v1.yaml](../../libs/contracts/openapi/carrier-workflow.v1.yaml). The Logic App for PostNord does not exist yet.

## When the outcome is unknown

The log says `Order … may or may not have a PostNord label`, the booking's status is `UNKNOWN` and the order stays `PACKED`. The admin app shows it as stuck after 15 minutes. Check with PostNord, then run one of these in the `integration` database:

```sql
-- No label was booked: allow a new booking.
delete from label_booking where order_id = '<order ID>' and status = 'UNKNOWN';

-- A label was booked: store its tracking number.
update label_booking set status = 'BOOKED', tracking_number = '<number>', booked_at = now()
where order_id = '<order ID>' and status = 'UNKNOWN';
```

Then move the message from `label.request.dlq` back to `label.request`, for example with **Move messages** in the RabbitMQ management UI (needs the shovel plugins). If you move it back before the database step, it returns to the dead-letter queue and nothing is booked.

## Messaging

| Direction | Name | Contract |
| --- | --- | --- |
| Consumes (RabbitMQ) | `label.request` | [v1](../../libs/contracts/amqp/label.request.v1.schema.json) |
| Sends (RabbitMQ) | the request's `reply-to`, normally `label.result` | [v1](../../libs/contracts/amqp/label.result.v1.schema.json) |

It uses no Kafka topics. The bridge to Service Bus and Event Grid comes in a later phase.

## Data

PostgreSQL database `integration` (Flyway, [db/migration](src/main/resources/db/migration)):

- `label_booking`: order ID, status, carrier, tracking number, links and times; one row per order

The shipping address is passed on to the carrier. It is never stored or logged here.

## Configuration

| Variable | Default | Meaning |
| --- | --- | --- |
| `PORT` | `8107` | HTTP port. It has no endpoints: 401 without a token, 404 with one. |
| `MANAGEMENT_PORT` | `9107` | Health probes without a token. Cluster-internal only. |
| `DB_HOST`, `POSTGRES_PORT` | `localhost`, `5432` | Database host and port |
| `POSTGRES_SERVICE_PASSWORD` | — | Password of the `integration` role |
| `RABBITMQ_HOST`, `RABBITMQ_PORT` | `localhost`, `5672` | RabbitMQ |
| `RABBITMQ_USER`, `RABBITMQ_PASSWORD` | `shop`, — | RabbitMQ login, from the repo's `.env` locally |
| `OIDC_ISSUER_URI` | `http://localhost:8080/realms/shop` | Issuer of incoming tokens |
| `CARRIER_MODE` | `simulator` in the `local` profile, otherwise `workflow` | See [Carrier](#carrier) |
| `CARRIER_WORKFLOW_URL` | — | The workflow's trigger URL. **A secret:** a Logic App's URL contains its access signature. Required with `workflow`. |
| `WORK_RETRY_DELAYS` | `1m,10m` | Waits before the second and third attempt. The first must be longer than `integration.booking-window` (50 s). |

## Run locally

```bash
docker compose up -d --wait                                   # repo root
./mvnw -pl services/integration-service spring-boot:run -Dspring-boot.run.profiles=local
```

**If your Postgres volume is older than this service,** add its database once. Existing databases are not changed:

```bash
docker compose restart postgres
docker compose exec postgres bash /docker-entrypoint-initdb.d/init-databases.sh
```

In Git Bash on Windows, write `//docker-entrypoint-initdb.d` instead of `/docker-entrypoint-initdb.d`.

## Tests

`./mvnw verify -pl services/integration-service -am` (needs Docker). The 70% coverage gate applies.

- **`IntegrationServiceIT`** runs Postgres and RabbitMQ via Testcontainers, with `FakeWorkflow` as the carrier. It covers the answer, repeated and simultaneous requests, retries, refusals, unknown outcomes, a booking left behind by a crash, malformed requests, and that the address never reaches the log.
- **`WorkflowLabelBookerTest`** covers what each answer from the carrier means, and that the client asks exactly once.
- **`SimulatedCarrierIT`** covers the `local` profile.
