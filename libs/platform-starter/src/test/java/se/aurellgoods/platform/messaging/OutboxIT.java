package se.aurellgoods.platform.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import se.aurellgoods.platform.testapp.TestApplication;
import se.aurellgoods.testsupport.Containers;

/** Outbox, relay and idempotent consumer against real Postgres and Kafka (the versions in docker-compose.yml). */
// DirtiesContext stops the relay before the next test class uses the shared Postgres and Kafka.
@DirtiesContext
@SpringBootTest(classes = TestApplication.class, webEnvironment = WebEnvironment.NONE, properties = {
        "spring.autoconfigure.exclude=",
        "platform.outbox.poll-interval=100ms"
})
class OutboxIT {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = Containers.postgres();

    @ServiceConnection
    static final KafkaContainer KAFKA = Containers.kafka();

    static {
        Containers.start(POSTGRES, KAFKA);
    }

    private static final Duration RECEIVE_TIMEOUT = Duration.ofSeconds(20);

    @Autowired
    private Outbox outbox;

    @Autowired
    private OutboxRelay relay;

    @Autowired
    private ProcessedEventCleanup processedEventCleanup;

    @Autowired
    private IdempotentConsumer idempotentConsumer;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    record OrderPlaced(String orderId, long totalOre) {
    }

    @Test
    void publishesCommittedEventWithKeyHeadersAndJsonPayload() {
        String topic = topic();
        UUID orderId = UUID.randomUUID();

        UUID eventId = transaction.execute(status -> {
            jdbc.update("insert into test_order (id, status) values (?, 'PLACED')", orderId);
            return outbox.publish(topic, orderId.toString(), "OrderPlaced", new OrderPlaced(orderId.toString(), 49900));
        });

        List<ConsumerRecord<String, String>> records = receive(topic, 1);
        ConsumerRecord<String, String> record = records.getFirst();
        assertThat(record.key()).isEqualTo(orderId.toString());
        assertThat(record.value()).contains("\"orderId\":\"" + orderId + "\"", "\"totalOre\":49900");
        assertThat(EventHeaders.eventId(record.headers())).isEqualTo(eventId);
        assertThat(header(record, EventHeaders.EVENT_TYPE)).isEqualTo("OrderPlaced");
        assertThat(Instant.parse(header(record, EventHeaders.OCCURRED_AT))).isBeforeOrEqualTo(Instant.now());
        assertThat(publishedAt(eventId)).isNotNull();
    }

    @Test
    void theCallerCanSayWhenAnEventOccurred() {
        String topic = topic();
        Instant occurredAt = Instant.parse("2026-12-28T10:15:30.123456Z");

        transaction.executeWithoutResult(status ->
                outbox.publish(topic, "prod-1", "StockChanged", new OrderPlaced("prod-1", 1), occurredAt));

        assertThat(header(receive(topic, 1).getFirst(), EventHeaders.OCCURRED_AT)).isEqualTo(occurredAt.toString());
    }

    @Test
    void rolledBackTransactionPublishesNothing() {
        String topic = topic();
        UUID orderId = UUID.randomUUID();

        transaction.executeWithoutResult(status -> {
            jdbc.update("insert into test_order (id, status) values (?, 'PLACED')", orderId);
            outbox.publish(topic, orderId.toString(), "OrderPlaced", Map.of("orderId", orderId.toString()));
            status.setRollbackOnly();
        });
        transaction.executeWithoutResult(status -> outbox.publish(topic, "marker", "Marker", Map.of("marker", true)));

        List<ConsumerRecord<String, String>> records = receive(topic, 1);
        assertThat(records.getFirst().key()).as("the rolled-back event never reaches Kafka").isEqualTo("marker");
        assertThat(jdbc.queryForObject("select count(*) from platform.outbox where topic = ?", Integer.class, topic)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from test_order where id = ?", Integer.class, orderId)).isZero();
    }

    @Test
    void eventsForOneKeyArriveInOrder() {
        String topic = topic();
        String orderId = UUID.randomUUID().toString();

        for (String step : List.of("placed", "paid", "packed", "shipped")) {
            transaction.executeWithoutResult(status -> outbox.publish(topic, orderId, "Step", Map.of("step", step)));
        }

        assertThat(receive(topic, 4)).extracting(ConsumerRecord::value).containsExactly(
                "{\"step\":\"placed\"}", "{\"step\":\"paid\"}", "{\"step\":\"packed\"}", "{\"step\":\"shipped\"}");
    }

    @Test
    void publishOutsideTransactionIsRejected() {
        assertThatIllegalStateException()
                .isThrownBy(() -> outbox.publish(topic(), "key", "Type", Map.of()))
                .withMessageContaining("transaction");
    }

    @Test
    void onlyTheInstanceHoldingTheLockPublishes() throws Exception {
        String topic = topic();
        UUID eventId;
        try (Connection otherPod = dataSource.getConnection()) {
            otherPod.createStatement().execute("select pg_advisory_lock(" + OutboxRelay.LOCK_KEY + ")");

            eventId = transaction.execute(status -> outbox.publish(topic, "k", "Type", Map.of("n", 1)));

            assertThat(relay.publishPending()).isZero();
            Thread.sleep(500); // several poll intervals
            assertThat(publishedAt(eventId)).as("not published while another instance holds the lock").isNull();

            otherPod.createStatement().execute("select pg_advisory_unlock(" + OutboxRelay.LOCK_KEY + ")");
        }

        assertThat(receive(topic, 1).getFirst().key()).isEqualTo("k");
    }

    @Test
    void unacknowledgedSendRollsBackAndIsRetriedLater() throws Exception {
        String topic = topic();
        relay.stop(); // only the failing relay below may touch the outbox for now
        try {
            ProducerFactory<String, String> silentKafka =
                    () -> new MockProducer<>(false, null, new StringSerializer(), new StringSerializer());
            OutboxProperties fastTimeout = new OutboxProperties(true, Duration.ofMillis(50), 100,
                    Duration.ofMillis(200), Duration.ofDays(7), Duration.ofHours(1));
            OutboxRelay failing = new OutboxRelay(dataSource, transactionManager, silentKafka, fastTimeout, Clock.systemUTC());

            UUID eventId = transaction.execute(status -> outbox.publish(topic, "k", "Type", Map.of("n", 1)));

            assertThatThrownBy(failing::publishPending).hasMessageContaining("did not acknowledge");
            failing.start(); // background runs keep failing without crashing the scheduler
            Thread.sleep(600);
            assertThat(failing.isRunning()).isTrue();
            failing.stop();
            assertThat(failing.isRunning()).isFalse();
            assertThat(publishedAt(eventId)).as("rolled back, still pending").isNull();
        } finally {
            relay.start();
        }

        assertThat(receive(topic, 1).getFirst().key()).as("a healthy relay sends it").isEqualTo("k");
    }

    @Test
    void cleanupDeletesOnlyOldPublishedRows() {
        UUID old = insertRow(Instant.now().minus(Duration.ofDays(8)));
        UUID recent = insertRow(Instant.now().minus(Duration.ofDays(1)));

        assertThat(relay.cleanup()).isGreaterThanOrEqualTo(1);

        assertThat(jdbc.queryForObject("select count(*) from platform.outbox where id = ?", Integer.class, old)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from platform.outbox where id = ?", Integer.class, recent)).isEqualTo(1);
    }

    @Test
    void processedEventCleanupDeletesExpiredIdsInBatchesAndKeepsRecentOnes() {
        String consumer = "test.cleanup." + UUID.randomUUID();
        List<UUID> expired = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            expired.add(insertProcessed(consumer, Instant.now().minus(Duration.ofDays(31))));
        }
        UUID recent = insertProcessed(consumer, Instant.now().minus(Duration.ofDays(29)));
        ProcessedEventCleanup cleanup = new ProcessedEventCleanup(dataSource,
                new ProcessedEventProperties(Duration.ofDays(30), Duration.ofHours(1), 2), Clock.systemUTC());

        assertThat(cleanup.cleanup()).as("three statements of at most two rows").isGreaterThanOrEqualTo(5);

        assertThat(jdbc.queryForObject("select count(*) from platform.processed_event where consumer = ?", Integer.class,
                consumer)).isEqualTo(1);
        assertThat(runOnceInTransaction(consumer, recent, () -> { })).as("a recent duplicate is still caught").isFalse();
        assertThat(runOnceInTransaction(consumer, expired.getFirst(), () -> { })).isTrue();
    }

    @Test
    void processedEventCleanupRunsInEveryServiceWithADatabase() {
        assertThat(processedEventCleanup.isRunning()).isTrue();
    }

    @Test
    void idempotentConsumerRunsEachEventOncePerConsumer() {
        UUID eventId = UUID.randomUUID();
        AtomicInteger runs = new AtomicInteger();

        assertThat(runOnceInTransaction("payment.order-placed", eventId, runs::incrementAndGet)).isTrue();
        assertThat(runOnceInTransaction("payment.order-placed", eventId, runs::incrementAndGet)).isFalse();
        assertThat(runOnceInTransaction("inventory.order-placed", eventId, runs::incrementAndGet)).isTrue();

        assertThat(runs).hasValue(2);
    }

    @Test
    void failedHandlerLeavesEventUnprocessedForRetry() {
        UUID eventId = UUID.randomUUID();
        AtomicInteger runs = new AtomicInteger();

        try {
            transaction.executeWithoutResult(s -> idempotentConsumer.runOnce("c", eventId, () -> {
                runs.incrementAndGet();
                throw new IllegalStateException("handler failed");
            }));
        } catch (IllegalStateException expected) {
            // rolled back together with the processed mark
        }

        assertThat(runOnceInTransaction("c", eventId, runs::incrementAndGet)).isTrue();
        assertThat(runs).hasValue(2);
    }

    @Test
    void idempotentConsumerOutsideTransactionIsRejected() {
        assertThatIllegalStateException()
                .isThrownBy(() -> idempotentConsumer.runOnce("c", UUID.randomUUID(), () -> { }));
    }

    @Test
    void platformAndServiceMigrationsKeepSeparateHistories() {
        assertThat(jdbc.queryForList("select script from public.flyway_schema_history where success and type = 'SQL'", String.class))
                .containsExactly("V1__test_orders.sql");
        assertThat(jdbc.queryForList("select script from platform.flyway_schema_history where success and type = 'SQL'", String.class))
                .containsExactly("V1__outbox_and_processed_events.sql", "V2__processed_event_cleanup_index.sql");
    }

    private boolean runOnceInTransaction(String consumer, UUID eventId, Runnable handler) {
        Boolean ran = transaction.execute(status -> idempotentConsumer.runOnce(consumer, eventId, handler));
        return Boolean.TRUE.equals(ran);
    }

    private static String topic() {
        return "test." + UUID.randomUUID();
    }

    private Timestamp publishedAt(UUID eventId) {
        return jdbc.queryForObject("select published_at from platform.outbox where id = ?", Timestamp.class, eventId);
    }

    private UUID insertProcessed(String consumer, Instant processedAt) {
        UUID eventId = UUID.randomUUID();
        jdbc.update("insert into platform.processed_event (consumer, event_id, processed_at) values (?, ?, ?)",
                consumer, eventId, Timestamp.from(processedAt));
        return eventId;
    }

    private UUID insertRow(Instant publishedAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into platform.outbox (id, topic, message_key, event_type, payload, occurred_at, published_at)
                values (?, 'test.cleanup', 'k', 'Type', '{}'::json, ?, ?)
                """, id, Timestamp.from(publishedAt), Timestamp.from(publishedAt));
        return id;
    }

    private static String header(ConsumerRecord<String, String> record, String name) {
        return new String(record.headers().lastHeader(name).value(), StandardCharsets.UTF_8);
    }

    private static List<ConsumerRecord<String, String>> receive(String topic, int count) {
        Properties config = new Properties();
        config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        config.put(ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID());
        config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (KafkaConsumer<String, String> consumer =
                     new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(topic));
            List<ConsumerRecord<String, String>> records = new ArrayList<>();
            Instant deadline = Instant.now().plus(RECEIVE_TIMEOUT);
            while (records.size() < count && Instant.now().isBefore(deadline)) {
                consumer.poll(Duration.ofMillis(250)).forEach(records::add);
            }
            assertThat(records).as("records on " + topic).hasSizeGreaterThanOrEqualTo(count);
            return records;
        }
    }
}
