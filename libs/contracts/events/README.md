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
| `inventory.stock-changed` | [v1](inventory.stock-changed.v1.schema.json) | inventory-service | catalog-service |

The saga topics in CLAUDE.md §6 get their schemas as each producing service is built.
