# Kafka: producing and consuming

A Kafka event is written once and read by every service that subscribes. The producer commits the state change and an outbox row together, and a relay sends that row to a topic. Each consumer group reads the topic at its own pace and remembers its place with an offset.

See also: [Kafka topics, producers and consumers](kafka.md) (every topic in the code today), [Outbox flow](outbox-flow.md) (the relay and its failure cases) and the Swedish version, [Kafka: producera och konsumera](kafka-producera-och-konsumera.md).

Sections: [Producing](#producing-write-the-fact-to-your-own-database-and-let-the-relay-send-it) · [Consuming](#consuming-each-group-reads-every-partition-and-each-event-is-handled-once) · [Rules](#the-rules-every-service-follows) · [Add an event](#adding-a-new-event-step-by-step) · [Config](#the-configuration-a-service-needs)

## Chart

```mermaid
flowchart LR
    subgraph pay["payment-service"]
        direction TB
        subgraph tx["one Postgres transaction"]
            payments["payments<br/>status = CAPTURED"]
            outbox["platform.outbox<br/>unpublished event row"]
        end
        relay["OutboxRelay<br/>advisory lock, batch<br/>send, wait for ack<br/>mark published"]
        tx -- after commit --> relay
    end
    subgraph topic["topic payment.captured · keyed by orderId · partition = murmur2(key) mod 3"]
        p0["P0"]
        p1["P1"]
        p2["P2"]
    end
    relay --> topic
    subgraph g1["group order-service"]
        o1["pod 1 · reads P0 P1"]
        o2["pod 2 · reads P2"]
    end
    subgraph g2["group fulfillment-service"]
        f1["pod 1 · reads P0 P1 P2"]
    end
    p0 --> o1
    p1 --> o1
    p2 --> o2
    p0 --> f1
    p1 --> f1
    p2 --> f1
```

The topic, partitions and consumer groups match this repo's `payment.captured`: 3 partitions, keyed by orderId, read by order-service (shown with two pods) and fulfillment-service. Kafka's default partitioner picks the partition: murmur2(key) mod 3. Each group has one pod per partition.

What happens when:

- **A payment is captured.** payment-service commits the payment and the outbox row in one transaction. The commit wakes OutboxRelay, which takes the advisory lock and reads unpublished rows in insertion order. The event is appended to the partition its orderId hashes to, Kafka acks, and the relay marks the row published. In each group, the pod that owns that partition inserts the `processed_event` row and runs the handler in one transaction, then commits the next offset.
- **The same event is sent again.** The relay sent the event, then the pod died before it marked the row published. A pod that starts later sends the same row again: same event ID, new offset. Each group finds the event ID in `processed_event`, so the handler doesn't run. It commits the offset and moves on.
- **order-service pod 2 stops.** It leaves the group, so Kafka rebalances the partitions: pod 1 now reads P0, P1 and P2 and picks up P2 at its committed offset, so no event is lost. fulfillment-service doesn't notice: groups are independent. When pod 2 joins again, Kafka rebalances once more and each pod resumes from the group's committed offsets.

## Producing: write the fact to your own database and let the relay send it

A service never calls `kafkaTemplate.send()` from business code. If it saved the order and then the send failed, or sent and then the commit failed, the two would disagree (a *dual write*). Instead the event is a row in `platform.outbox`, committed in the same transaction as the state change.

1. **The state change and the outbox row commit together.** `Outbox.publish()` requires an active transaction. If the transaction rolls back, there's no event.
2. **After the commit, the relay wakes up.** `afterCommit` runs once per transaction, so the event goes out at once. A poll every few seconds catches anything a crashed pod left behind.
3. **One pod relays at a time.** A Postgres advisory lock (`pg_try_advisory_xact_lock`) stops two pods from sending at once. The relay reads unpublished rows in insertion order, which keeps each order's events in order.
4. **It sends with headers and waits for Kafka's ack.** The key is the orderId. The headers are the event ID, the event type and when it happened. The producer is idempotent, so Kafka drops its own network retries.
5. **Then it marks the rows published.** If Kafka doesn't ack, the transaction rolls back and the rows go out on the next run. If the pod dies after the send but before the mark, the event is sent twice. That makes delivery *at-least-once*.

### The business code: order-service places an order

`order-service · checkout/OrderWriter.java`

```java
@Transactional
OrderView create(UUID orderId, String customerId, String customerEmail,
        List<OrderLine> lines, String currency,
        ShippingAddress address, String returnUrl) {
    Order order = Order.placed(orderId, "SO-" + orders.nextNumber(),
            customerId, customerEmail, lines, currency, address,
            returnUrl, clock.instant());
    entityManager.persist(order);   // the state change
    entityManager.flush();
    events.placed(order);           // the outbox row, same transaction
    return OrderView.of(order);
}
```

`order-service · order/OrderEvents.java`

```java
public static final String ORDER_PLACED = "order.placed";

// No address or email: personal data stays in order-service.
record OrderPlaced(String orderId, String number, String customerId,
        List<Line> lines, Money total, String returnUrl, String placedAt) {}

public void placed(Order order) {
    outbox.publish(ORDER_PLACED,                 // topic: a past-tense fact
            order.getId().toString(),            // key: the orderId
            "OrderPlaced",                       // event type header
            new OrderPlaced(...));                 // payload, sent as JSON
}
```

### The plumbing: platform-starter's outbox and relay

`platform-starter · messaging/Outbox.java`

```java
public UUID publish(String topic, String key, String eventType, Object payload) {
    Transactions.requireActive("Outbox.publish");
    UUID id = UUID.randomUUID();
    jdbc.update("""
        insert into platform.outbox
          (id, topic, message_key, event_type, payload, occurred_at)
        values (?, ?, ?, ?, cast(? as json), ?)
        """, id, topic, key, eventType,
        jsonMapper.writeValueAsString(payload),
        Timestamp.from(clock.instant()));
    wakeAfterCommit();   // the relay runs once this commits
    return id;
}
```

`platform-starter · messaging/OutboxRelay.java (shortened)`

```java
int publishPending() {
    return transaction.execute(status -> {
        if (!tryAdvisoryLock()) return 0;    // another pod is relaying
        List<PendingEvent> batch = jdbc.query("""
            select ... from platform.outbox
            where published_at is null order by seq limit ?
            """, PENDING_EVENT, properties.batchSize());
        awaitAll(batch.stream().map(this::send).toList());  // wait for acks
        markPublished(batch);                         // same transaction
        return batch.size();
    });
}

private CompletableFuture<SendResult<String, String>> send(PendingEvent e) {
    var record = new ProducerRecord<>(e.topic(), e.key(), e.payload());
    record.headers()
        .add(EventHeaders.EVENT_ID, bytes(e.id()))
        .add(EventHeaders.EVENT_TYPE, bytes(e.type()))
        .add(EventHeaders.OCCURRED_AT, bytes(e.occurredAt()));
    return kafka.send(record);
}
```

## Consuming: each group reads every partition, and each event is handled once

A **consumer group** is one service. Here the group ID is the service name (`spring.kafka.consumer.group-id`). Kafka gives each partition to exactly one pod in the group. A pod reads its partitions in offset order and commits the next offset when the listener returns. A different group reads the same events independently: that's how one `payment.captured` reaches both order-service and fulfillment-service.

| Fact | Detail |
| --- | --- |
| **3 partitions per topic** | So at most 3 pods per service read a topic in parallel. A fourth pod would sit idle. Set in `local/kafka/create-topics.sh`. |
| **Keyed by orderId** | The same key always hashes to the same partition, so one order's events arrive in order. Different orders run in parallel. |
| **At-least-once** | A replay or a crash before the offset commit means the same event can arrive twice. Every handler must be idempotent. |
| **Retried, never dropped** | A handler that throws is retried after 1 s, doubling to at most 1 min, until it works (`platform.kafka.retry`). Malformed events are logged and skipped. |

### The listener: order-service reacts to payment.captured

`order-service · saga/SagaEventsListener.java`

```java
@KafkaListener(topics = "${order.topics.payment-captured}")
@Transactional
public void onPaymentCaptured(ConsumerRecord<String, String> record) {
    handle(record, event ->
        saga.advance(orderId(event), OrderStatus.PAYMENT_CAPTURED, null));
}

// Check everything first, so a bad event never rolls anything back.
private void handle(ConsumerRecord<String, String> record,
        Predicate<SagaEvent> valid, Consumer<SagaEvent> action) {
    UUID eventId;
    SagaEvent event;
    try {
        eventId = EventHeaders.eventId(record.headers());
        event = jsonMapper.readValue(record.value(), SagaEvent.class);
        orderId(event);
        if (!valid.test(event)) throw new IllegalArgumentException(...);
    } catch (RuntimeException e) {
        skip(record, e);   // logged without payload; partition keeps moving
        return;
    }
    idempotentConsumer.runOnce("order-service." + record.topic(),
            eventId, () -> action.accept(event));
}
```

### The duplicate guard: platform-starter's IdempotentConsumer

`platform-starter · messaging/IdempotentConsumer.java`

```java
// Runs inside the listener's transaction.
public boolean runOnce(String consumer, UUID eventId, Runnable handler) {
    Transactions.requireActive("IdempotentConsumer.runOnce");
    int inserted = jdbc.update("""
        insert into platform.processed_event (consumer, event_id)
        values (?, ?) on conflict do nothing
        """, consumer, eventId);
    if (inserted == 0) {
        return false;      // seen before: skip, offset still commits
    }
    handler.run();          // commits with the processed_event row
    return true;
}
```

The marker row and the handler's changes commit together. If the handler fails, both roll back and the retry runs it again. If it succeeds, any later copy of that event ID is a no-op. That makes at-least-once delivery behave like exactly-once processing.

## The rules every service follows

| Rule | Why | Where it lives |
| --- | --- | --- |
| Kafka carries facts in the past tense (`order.placed`). Commands and work go to RabbitMQ. | A fact has any number of readers and is never "done". A command has one worker and is acknowledged. | CLAUDE.md §5 |
| Every topic is keyed by orderId. | Ordering is per partition, so one order's steps stay in sequence. | `Outbox.publish(topic, key, …)` |
| Publish through the outbox only, inside the state change's transaction. | No dual writes: the event exists exactly when the change committed. | `Outbox`, `OutboxRelay` |
| Every listener is `@Transactional` and wraps its work in `runOnce`. | Delivery is at-least-once, so duplicates are normal. | `IdempotentConsumer` |
| Validate before you record. Skip malformed events. | One bad record mustn't block a partition forever. | Each service's `SagaEventsListener` |
| Change the contract first, and keep it backward compatible. | Old and new consumers read the same topic during a rollout. | `libs/contracts/events/*.v1.schema.json` |
| No personal data in events. | Topics are retained and read by many services. | ADR 0004 |

## Adding a new event, step by step

An example: fulfillment-service should tell the world a pick job was claimed. Call the topic `fulfillment.picking-started`.

1. **Write the contract.** Add `libs/contracts/events/fulfillment.picking-started.v1.schema.json` with `orderId` required and nothing personal. Add a contract test in `tests/contract`.
2. **Create the topic.** Add it to the loop in `local/kafka/create-topics.sh`, because auto-create is off. For AKS it will be a Strimzi `KafkaTopic` resource with the same 3 partitions, once the Helm charts in `deploy/` exist.
3. **Produce it from the state change.** In the service method that already changes state, inside its `@Transactional`, call `outbox.publish("fulfillment.picking-started", orderId.toString(), "PickingStarted", new PickingStarted(...))`. Use a record for the payload.
4. **Name the topic in config.** Under the consuming service's `topics:` block, e.g. `order.topics.picking-started: fulfillment.picking-started`, and refer to it as `${order.topics.picking-started}`.
5. **Consume it.** Write a `@KafkaListener` + `@Transactional` method. Parse and validate first, skip bad records, then call `idempotentConsumer.runOnce("order-service.fulfillment.picking-started", eventId, ...)`.
6. **Test it against real Kafka.** In the service's Testcontainers IT, check that the outbox row appears in the same transaction as the change. Then send the same event ID twice and check the effect happens once.
7. **Document it.** Add the topic to both services' README event tables, and to the saga table in CLAUDE.md §6 if it's part of the saga.

### The skeleton to copy

Producer and consumer, using platform-starter:

```java
// fulfillment-service: the producer
@Service
@RequiredArgsConstructor
class PickJobs {
    static final String PICKING_STARTED = "fulfillment.picking-started";
    record PickingStarted(String orderId, String claimedAt) {}

    private final PickJobRepository jobs;
    private final Outbox outbox;
    private final Clock clock;

    @Transactional
    public void claim(UUID jobId, String picker) {
        PickJob job = jobs.findById(jobId).orElseThrow();
        job.claim(picker, clock.instant());                    // state change
        outbox.publish(PICKING_STARTED, job.getOrderId().toString(),
                "PickingStarted",
                new PickingStarted(job.getOrderId().toString(),
                        clock.instant().toString()));          // same transaction
    }
}

// order-service: the consumer
@Slf4j
@Component
@RequiredArgsConstructor
class PickingStartedListener {
    record PickingStarted(String orderId, String claimedAt) {}

    private final IdempotentConsumer idempotentConsumer;
    private final JsonMapper jsonMapper;
    private final OrderSaga saga;

    @KafkaListener(topics = "${order.topics.picking-started}")
    @Transactional
    public void on(ConsumerRecord<String, String> record) {
        UUID eventId;
        UUID orderId;
        try {
            eventId = EventHeaders.eventId(record.headers());
            orderId = UUID.fromString(
                    jsonMapper.readValue(record.value(), PickingStarted.class).orderId());
        } catch (RuntimeException e) {
            log.warn("Skipping malformed event {}-{}@{}",
                    record.topic(), record.partition(), record.offset());
            return;
        }
        idempotentConsumer.runOnce("order-service." + record.topic(), eventId,
                () -> saga.pickingStarted(orderId));
    }
}
```

An illustration: `PickJobs.claim`, `PickingStartedListener` and `saga.pickingStarted` don't exist in the repo. Everything they call (`Outbox`, `IdempotentConsumer`, `EventHeaders`) is real platform-starter API.

## The configuration a service needs

`order-service · application.yml`

```yaml
spring:
  kafka:
    bootstrap-servers: ${KAFKA_BOOTSTRAP_SERVERS:localhost:9092}
    consumer:
      group-id: order-service          # one group per service
      auto-offset-reset: earliest      # a new group starts at the beginning

order:
  topics:
    reservation-failed: inventory.reservation-failed
    payment-captured: payment.captured
    payment-failed: payment.failed
    packed: fulfillment.packed
    shipped: fulfillment.shipped
```

That's all a service writes. platform-starter brings the rest:

- the `Outbox` and `OutboxRelay` beans, and the `platform.outbox` and `platform.processed_event` tables, created by Flyway in the `platform` schema
- the `IdempotentConsumer`, plus a cleanup job for old processed-event rows
- a `DefaultErrorHandler` with exponential backoff (1 s → 2 s → … → 1 min, then forever), tuned with `platform.kafka.retry.*`
- String keys and JSON-string values on both sides

Locally, `docker compose up -d` starts Kafka 4.4 in KRaft mode on `localhost:9092` and runs `create-topics.sh`. In AKS, Strimzi runs Kafka and owns the topics.

Based on this repo's `libs/platform-starter`, order-service, payment-service and `local/kafka/create-topics.sh`.
