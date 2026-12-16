# ADR 0002: Outbox storage, event format and health probes

- Status: Accepted
- Date: 2026-12-16

## Context

Every service follows the reliability rules in CLAUDE.md §6: a transactional outbox, idempotent consumers and no dual writes. These belong in `libs/platform-starter` (§8). Three questions were open:

- which tool migrates the outbox tables
- how events are serialized before the Avro schemas and a registry exist
- how Kubernetes probes reach a service when §7 says every endpoint needs a token

## Decisions

1. **Flyway for schema migrations.** Spring Boot supports it directly, and migrations are plain SQL. The starter's own tables (`outbox`, `processed_event`) live in a separate `platform` schema with their own Flyway history. A service's migrations (`db/migration`) and history stay in its default schema, so version numbers never collide and neither Flyway run has to baseline over the other's tables.
2. **JSON events for now, Avro later.**
   - Each event is a JSON value on a Kafka record keyed by the aggregate ID (the `orderId` for saga topics).
   - The headers `event-id`, `event-type` and `occurred-at` carry the metadata, so the value is only the payload. Switching the value to Avro later doesn't change the envelope.
   - The outbox column is `json`, not `jsonb`, so the bytes sent are exactly the bytes written.
   - Avro and a schema registry (Apicurio or Confluent) remain the target from §5. Adopting them needs its own decision and container.
3. **Health probes without a token, only on a separate management port.**
   - When `management.server.port` differs from the application port, `/actuator/health/**` on that port is open. That covers liveness and readiness.
   - Everything else still needs a token, including the other actuator endpoints and the health endpoint on the application port.
   - The management port must not be exposed through the Service or APIM, only to the kubelet.
   - Rejected: authenticated probes (kubelet cannot get a token), and an open health endpoint on the application port (reachable through APIM).

## How the outbox works

- `Outbox.publish(topic, key, type, payload)` inserts a row in the caller's transaction, and refuses to run outside one.
- `OutboxRelay` runs on a background thread in each pod. Each pod tries `pg_try_advisory_xact_lock`, so only one pod per service relays at a time. That keeps per-key order without coordination.
- The relay sends a batch in insertion order, waits for Kafka to acknowledge, then marks the rows published in the same transaction.
- If Kafka fails or a pod dies, the transaction rolls back and another run retries the rows. Delivery is at-least-once.
- `IdempotentConsumer.runOnce(consumer, eventId, handler)` records `(consumer, eventId)` in the handler's transaction. Duplicates are skipped, and a failed handler leaves the event unprocessed for redelivery.
- Published rows are deleted after 7 days. Processed-event rows are kept.

## Consequences

- Services that include JDBC, Flyway and Kafka get the outbox automatically. Services with only a database (notification-service) get `IdempotentConsumer`.
- One relay per service limits outbox throughput to what one pod can send. That is ample for the MVP target of 20 orders/s.
- The relay holds a database transaction while waiting for Kafka (up to the 10 s send timeout).
- The relay uses String serializers and non-transactional sends. A service must not set `spring.kafka.producer.transaction-id-prefix` without revisiting this.
- Consumers must read the event ID from the `event-id` header (`EventHeaders.eventId`).
