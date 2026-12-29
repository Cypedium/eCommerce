# Event contracts

Kafka event payloads as JSON Schema, one file per topic and major version. Events are JSON until Avro and a schema registry are adopted ([ADR 0002](../../../docs/adr/0002-outbox-events-and-health-probes.md)).

Every record has:

- **Key:** the aggregate ID. That is the `orderId` for saga topics and the `productId` for stock topics.
- **Value:** the JSON payload described here.
- **Headers:** `event-id` (UUID, used for deduplication), `event-type`, and `occurred-at` (ISO-8601). The platform-starter outbox adds them.

Rules (CLAUDE.md §5):

- **Backward compatible only:** add optional fields, never remove or rename one. Consumers must ignore unknown fields (`additionalProperties: true`).
- **Breaking changes** get a new topic version file (`.v2`) and a migration plan.

| Topic | Schema | Producer | Consumers |
| --- | --- | --- | --- |
| `order.placed` | [v1](order.placed.v1.schema.json) | order-service | payment-service |
| `inventory.stock-changed` | [v1](inventory.stock-changed.v1.schema.json) | inventory-service | catalog-service |
| `inventory.stock-reserved` | [v1](inventory.stock-reserved.v1.schema.json) | inventory-service | payment-service |
| `inventory.reservation-failed` | [v1](inventory.reservation-failed.v1.schema.json) | inventory-service | order-service |
| `payment.authorized` | [v1](payment.authorized.v1.schema.json) | payment-service | order-service, inventory-service |
| `payment.captured` | [v1](payment.captured.v1.schema.json) | payment-service | inventory-service, order-service, fulfillment-service, notification-service |
| `payment.failed` | [v1](payment.failed.v1.schema.json) | payment-service | inventory-service, order-service |
| `fulfillment.packed` | [v1](fulfillment.packed.v1.schema.json) | fulfillment-service | order-service, fulfillment-service (label request) |
| `fulfillment.shipped` | [v1](fulfillment.shipped.v1.schema.json) | fulfillment-service | order-service, notification-service |

Every saga topic in CLAUDE.md §6 has a schema. RabbitMQ commands are in [../amqp](../amqp/README.md).
