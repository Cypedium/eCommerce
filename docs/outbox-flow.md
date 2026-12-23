# Outbox flow

How `libs/platform-starter` publishes saga events so that none is lost and none is acted on twice. `Outbox` writes the event in the service's own database transaction, `OutboxRelay` moves it to Kafka, and `IdempotentConsumer` drops the duplicates that at-least-once delivery allows. The example is fulfillment-service publishing `fulfillment.packed`.

See also: [Kafka topics, producers and consumers](kafka.md) and [Kafka: producing and consuming](kafka-producing-and-consuming.md).

## Chart

```mermaid
sequenceDiagram
    autonumber
    participant Svc as fulfillment-service<br/>(your code)
    participant DB as Service database<br/>(Postgres)
    participant Relay as OutboxRelay<br/>(thread in every pod)
    participant Kafka as Kafka<br/>fulfillment.packed
    participant Con as Consumer<br/>(IdempotentConsumer)

    Note over Svc,DB: Transaction 1: the service's own
    Svc->>DB: update pick_job set status = PACKED
    Svc->>DB: insert into platform.outbox (published_at null)
    Svc->>DB: commit (both rows, or neither)
    Svc-->>Relay: after commit: wakeUp()<br/>(otherwise it polls every 500 ms)

    Note over Relay,Kafka: Transaction 2: the relay's
    Relay->>DB: pg_try_advisory_xact_lock (one pod relays at a time)
    Relay->>DB: select unsent rows, up to 100, order by seq
    Relay->>Kafka: send, key = orderId<br/>headers event-id, event-type, occurred-at
    Kafka-->>Relay: ack (waits up to 10 s)
    Relay->>DB: update outbox set published_at = now()
    Relay->>DB: commit
    alt no ack within 10 s
        Relay->>DB: roll back: rows stay unsent, retried next run
    end

    Note over Kafka,Con: At least once
    Kafka->>Con: deliver the event
    Con->>Con: insert into processed_event<br/>on conflict do nothing
    alt new event ID
        Con->>Con: run the handler in the same transaction, commit
    else seen before
        Con->>Con: skip it (a duplicate)
    end
```

Two transactions do the work. The service's own transaction commits the change and the event row together, so there is never a change without its event or an event without its change. The relay's transaction sends unsent rows and marks them sent only after Kafka acknowledges them. Delivery is at least once; the consumer's record of event IDs makes the effect happen exactly once.

## The three parts

| Part | Class | What it does |
| --- | --- | --- |
| Outbox | `messaging/Outbox.java` | `publish(topic, key, eventType, payload)` inserts a row into `platform.outbox` and requires an active transaction. After that transaction commits, it wakes the relay once, however many events it wrote. A rollback wakes nothing. |
| Relay | `messaging/OutboxRelay.java` | Background thread in every pod. Takes the advisory lock, reads up to 100 unsent rows in `seq` order, sends them, waits for Kafka's ack, sets `published_at` and commits. Runs on wake-up and otherwise every 500 ms. Deletes sent rows older than 7 days once an hour. |
| Idempotent consumer | `messaging/IdempotentConsumer.java` | `runOnce(consumer, eventId, handler)` inserts `(consumer, event_id)` into `platform.processed_event` in the listener's transaction. A new ID runs the handler; a known one is skipped. If the handler fails, the mark rolls back with it. |

The tables live in a separate `platform` schema with their own Flyway history (`PlatformSchema`, `resources/db/platform/V1__outbox_and_processed_events.sql`), so a service's own migrations never touch them.

## When something fails, no event is lost or acted on twice

| What fails | What happens |
| --- | --- |
| The service's transaction rolls back | No event row is written and the relay is not woken. Other services never hear of a change that did not happen. |
| Kafka is down | No ack within 10 s, so the relay rolls back and the rows stay unsent. It tries again on every run until Kafka answers. |
| A pod dies before sending | The rows are already committed in the database. Another pod's 500 ms poll finds and sends them. |
| A pod dies after the ack, before marking | The batch is sent a second time. Consumers find its event IDs in `processed_event` and skip them. |
| Two pods run the relay at once | The advisory lock lets one through; the other skips that run. One sender per service keeps each order's events in order. |
| A consumer's handler throws | Its `processed_event` mark rolls back with the handler. The listener retries with backoff (1 s, doubling, at most 1 min apart) and holds the partition, so later events for that order wait (`PlatformKafkaAutoConfiguration`). |

## Defaults

Each is a setting a service can override.

| Default | Meaning | Property |
| --- | --- | --- |
| 500 ms | Relay poll when not woken | `platform.outbox.poll-interval` |
| 100 | Rows per relay transaction | `platform.outbox.batch-size` |
| 10 s | Wait for Kafka's ack | `platform.outbox.send-timeout` |
| 7 days | Sent rows kept | `platform.outbox.retention` |
| 1 h | Clean-up of sent rows | `platform.outbox.cleanup-interval` |
| 30 days | Processed event IDs kept (longer than Kafka's 7-day topic retention) | `platform.processed-events.retention` |
| 1 s → 1 min | Listener retry backoff | `platform.kafka.retry.*` |

`platform.outbox.enabled=false` turns the outbox and relay off in a service that never publishes.

## In the saga

fulfillment-service publishes `fulfillment.packed` through the outbox when a pick job is packed. The relay sends it to Kafka, and fulfillment-service itself consumes it once to request the shipping label, so the label request is retried like any other consumer ([kafka.md](kafka.md)). This is how the CLAUDE.md requirements "transactional outbox, no dual writes", "idempotent consumers" and "killing any one pod loses no orders" are met.
