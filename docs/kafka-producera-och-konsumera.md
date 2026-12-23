# Kafka: producera och konsumera

En Kafka-händelse skrivs en gång och läses av varje tjänst som prenumererar. Producenten committar tillståndsändringen och en outbox-rad tillsammans, och ett relä skickar raden vidare till en topic. Varje konsumentgrupp läser topicen i sin egen takt och håller reda på var den är med en offset.

Se också: [Kafka topics, producers and consumers](kafka.md) (alla topics i koden i dag), [Outbox flow](outbox-flow.md) (reläet och vad som händer när något går fel) och den engelska versionen, [Kafka: producing and consuming](kafka-producing-and-consuming.md).

Avsnitt: [Producera](#producera-skriv-faktumet-till-din-egen-databas-och-låt-reläet-skicka-det) · [Konsumera](#konsumera-varje-grupp-läser-varje-partition-och-varje-händelse-hanteras-en-gång) · [Regler](#reglerna-som-varje-tjänst-följer) · [Lägg till en händelse](#lägg-till-en-ny-händelse-steg-för-steg) · [Konfiguration](#konfigurationen-en-tjänst-behöver)

## Diagram

```mermaid
flowchart LR
    subgraph pay["payment-service"]
        direction TB
        subgraph tx["en Postgres-transaktion"]
            payments["payments<br/>status = CAPTURED"]
            outbox["platform.outbox<br/>opublicerad händelserad"]
        end
        relay["OutboxRelay<br/>advisory lock, batch<br/>skicka, vänta på ack<br/>markera publicerad"]
        tx -- efter commit --> relay
    end
    subgraph topic["topic payment.captured · nycklad på orderId · partition = murmur2(key) mod 3"]
        p0["P0"]
        p1["P1"]
        p2["P2"]
    end
    relay --> topic
    subgraph g1["grupp order-service"]
        o1["pod 1 · läser P0 P1"]
        o2["pod 2 · läser P2"]
    end
    subgraph g2["grupp fulfillment-service"]
        f1["pod 1 · läser P0 P1 P2"]
    end
    p0 --> o1
    p1 --> o1
    p2 --> o2
    p0 --> f1
    p1 --> f1
    p2 --> f1
```

Topic, partitioner och konsumentgrupper motsvarar repots `payment.captured`: 3 partitioner, nycklade på orderId, lästa av order-service (visad med två poddar) och fulfillment-service. Kafkas standardpartitionerare väljer partition: murmur2(key) mod 3. Varje grupp har en pod per partition.

Vad som händer när:

- **En betalning genomförs.** payment-service committar betalningen och outbox-raden i en transaktion. Committen väcker OutboxRelay, som tar advisory lock och läser opublicerade rader i den ordning de skrevs. Händelsen läggs till i den partition som orderId hashas till, Kafka kvitterar och reläet markerar raden som publicerad. I varje grupp lägger podden som äger partitionen in raden i `processed_event` och kör hanteraren i en transaktion, och committar sedan nästa offset.
- **Samma händelse skickas igen.** Reläet skickade händelsen, och sedan dog podden innan den hann markera raden som publicerad. En pod som startar senare skickar samma rad igen: samma händelse-ID, ny offset. Varje grupp hittar händelse-ID:t i `processed_event`, så hanteraren körs inte. Den committar offseten och går vidare.
- **order-service pod 2 stoppas.** Den lämnar gruppen, så Kafka **ombalanserar** partitionerna: pod 1 läser nu P0, P1 och P2 och tar över P2 vid dess committade offset, så ingen händelse går förlorad. fulfillment-service märker ingenting: grupperna är oberoende av varandra. När pod 2 går med igen ombalanserar Kafka en gång till, och varje pod fortsätter från gruppens committade offsets.

## Producera: skriv faktumet till din egen databas och låt reläet skicka det

En tjänst anropar aldrig `kafkaTemplate.send()` från affärskoden. Om den sparade ordern och sändningen sedan misslyckades, eller skickade och committen sedan misslyckades, skulle de två inte stämma överens (en *dual write*). I stället är händelsen en rad i `platform.outbox`, som committas i samma transaktion som tillståndsändringen.

1. **Tillståndsändringen och outbox-raden committas tillsammans.** `Outbox.publish()` kräver en aktiv transaktion. Rullas transaktionen tillbaka blir det ingen händelse.
2. **Efter committen vaknar reläet.** `afterCommit` körs en gång per transaktion, så händelsen går ut direkt. En pollning med några sekunders mellanrum fångar det som en kraschad pod lämnade efter sig.
3. **En pod i taget skickar.** Ett advisory lock i Postgres (`pg_try_advisory_xact_lock`) hindrar två poddar från att skicka samtidigt. Reläet läser opublicerade rader i den ordning de skrevs, så varje orders händelser behåller sin ordning.
4. **Det skickar med headers och väntar på Kafkas ack.** Nyckeln är orderId. Headers är händelse-ID, händelsetyp och när den inträffade. Producenten är idempotent, så Kafka kastar dess egna omförsök vid nätverksfel.
5. **Sedan markerar det raderna som publicerade.** Om Kafka inte kvitterar rullas transaktionen tillbaka och raderna skickas vid nästa körning. Dör podden efter sändningen men före markeringen skickas händelsen två gånger. Därför är leveransen *at-least-once* (minst en gång).

### Affärskoden: order-service lägger en order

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

### Rörmokeriet: platform-starters outbox och relä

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

`platform-starter · messaging/OutboxRelay.java (förkortad)`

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

## Konsumera: varje grupp läser varje partition, och varje händelse hanteras en gång

En **konsumentgrupp** är en tjänst. Här är grupp-ID:t tjänstens namn (`spring.kafka.consumer.group-id`). Kafka ger varje partition till exakt en pod i gruppen. En pod läser sina partitioner i offsetordning och committar nästa offset när listenern returnerar. En annan grupp läser samma händelser oberoende av den första: så når en och samma `payment.captured` både order-service och fulfillment-service.

| Faktum | Detalj |
| --- | --- |
| **3 partitioner per topic** | Så högst 3 poddar per tjänst läser en topic parallellt. En fjärde pod skulle stå sysslolös. Sätts i `local/kafka/create-topics.sh`. |
| **Nycklad på orderId** | Samma nyckel hashas alltid till samma partition, så en orders händelser kommer i ordning. Olika ordrar behandlas parallellt. |
| **At-least-once** | En omsändning eller en krasch före offset-committen gör att samma händelse kan komma två gånger. Varje hanterare måste vara idempotent. |
| **Försöker igen, tappar aldrig** | En hanterare som kastar ett undantag körs igen efter 1 s, med dubblad väntetid upp till högst 1 min, tills den lyckas (`platform.kafka.retry`). Felformade händelser loggas och hoppas över. |

### Listenern: order-service reagerar på payment.captured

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

### Dubblettspärren: platform-starters IdempotentConsumer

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

Markeringsraden och hanterarens ändringar committas tillsammans. Misslyckas hanteraren rullas båda tillbaka och omförsöket kör den igen. Lyckas den gör varje senare kopia av samma händelse-ID ingenting. Så beter sig at-least-once-leverans som exactly-once-behandling.

## Reglerna som varje tjänst följer

| Regel | Varför | Var den finns |
| --- | --- | --- |
| Kafka bär fakta i dåtid (`order.placed`). Kommandon och arbetsuppgifter går till RabbitMQ. | Ett faktum kan ha hur många läsare som helst och blir aldrig "klart". Ett kommando har en utförare och kvitteras. | CLAUDE.md §5 |
| Varje topic är nycklad på orderId. | Ordningen gäller per partition, så en orders steg kommer i tur och ordning. | `Outbox.publish(topic, key, …)` |
| Publicera bara via outboxen, inuti tillståndsändringens transaktion. | Inga dual writes: händelsen finns om och endast om ändringen committades. | `Outbox`, `OutboxRelay` |
| Varje listener är `@Transactional` och lägger sitt arbete i `runOnce`. | Leveransen är at-least-once, så dubbletter är normalt. | `IdempotentConsumer` |
| Validera innan du registrerar. Hoppa över felformade händelser. | En trasig post får inte blockera en partition för alltid. | Varje tjänsts `SagaEventsListener` |
| Ändra kontraktet först, och håll det bakåtkompatibelt. | Gamla och nya konsumenter läser samma topic under en utrullning. | `libs/contracts/events/*.v1.schema.json` |
| Inga personuppgifter i händelser. | Topics sparas och läses av många tjänster. | ADR 0004 |

## Lägg till en ny händelse, steg för steg

Ett exempel: fulfillment-service ska berätta för omvärlden att ett plockjobb har tagits. Kalla topicen `fulfillment.picking-started`.

1. **Skriv kontraktet.** Lägg till `libs/contracts/events/fulfillment.picking-started.v1.schema.json` med `orderId` som obligatoriskt fält och inga personuppgifter. Lägg till ett kontraktstest i `tests/contract`.
2. **Skapa topicen.** Lägg till den i loopen i `local/kafka/create-topics.sh`, eftersom auto-create är avstängt. I AKS blir den en Strimzi-resurs av typen `KafkaTopic` med samma 3 partitioner, när Helm-diagrammen i `deploy/` finns.
3. **Producera den från tillståndsändringen.** I tjänstemetoden som redan ändrar tillstånd, inuti dess `@Transactional`, anropa `outbox.publish("fulfillment.picking-started", orderId.toString(), "PickingStarted", new PickingStarted(...))`. Använd en record för innehållet.
4. **Namnge topicen i konfigurationen.** Under den konsumerande tjänstens `topics:`-block, t.ex. `order.topics.picking-started: fulfillment.picking-started`, och referera till den som `${order.topics.picking-started}`.
5. **Konsumera den.** Skriv en metod med `@KafkaListener` + `@Transactional`. Tolka och validera först, hoppa över trasiga poster och anropa sedan `idempotentConsumer.runOnce("order-service.fulfillment.picking-started", eventId, ...)`.
6. **Testa mot riktig Kafka.** I tjänstens Testcontainers-IT: kontrollera att outbox-raden skrivs i samma transaktion som ändringen. Skicka sedan samma händelse-ID två gånger och kontrollera att effekten sker en gång.
7. **Dokumentera.** Lägg till topicen i båda tjänsternas händelsetabeller i README, och i sagatabellen i CLAUDE.md §6 om den ingår i sagan.

### Skelettet att kopiera

Producent och konsument, med platform-starter:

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

En illustration: `PickJobs.claim`, `PickingStartedListener` och `saga.pickingStarted` finns inte i repot. Allt de anropar (`Outbox`, `IdempotentConsumer`, `EventHeaders`) är verkligt API i platform-starter.

## Konfigurationen en tjänst behöver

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

Det är allt en tjänst skriver. platform-starter står för resten:

- bönorna `Outbox` och `OutboxRelay`, och tabellerna `platform.outbox` och `platform.processed_event`, som Flyway skapar i schemat `platform`
- `IdempotentConsumer`, plus ett städjobb för gamla rader i processed_event
- en `DefaultErrorHandler` med exponentiell backoff (1 s → 2 s → … → 1 min, sedan i all evighet), som justeras med `platform.kafka.retry.*`
- strängnycklar och JSON-strängar som värden på båda sidor

Lokalt startar `docker compose up -d` Kafka 4.4 i KRaft-läge på `localhost:9092` och kör `create-topics.sh`. I AKS kör Strimzi Kafka och äger topics.

Bygger på repots `libs/platform-starter`, order-service, payment-service och `local/kafka/create-topics.sh`.
