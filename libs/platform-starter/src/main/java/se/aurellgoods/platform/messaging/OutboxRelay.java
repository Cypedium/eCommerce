package se.aurellgoods.platform.messaging;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.sql.DataSource;

import lombok.extern.slf4j.Slf4j;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Publishes committed outbox rows to Kafka in insertion order, then marks them published in the same transaction.
 * If Kafka does not acknowledge, the transaction rolls back and the rows are retried on the next run, so delivery is
 * at-least-once (consumers deduplicate with {@link IdempotentConsumer}). A Postgres advisory lock lets only one pod
 * per service relay at a time, which keeps per-key order; a killed pod leaves its rows for the next one.
 *
 * <p>The relay runs when {@link #wakeUp()} is called (after a transaction that published commits) and otherwise every
 * poll interval. Polling catches what a wake-up misses: events committed by a pod that crashed before sending, or a
 * run that found the lock taken by another pod.
 */
@Slf4j
public class OutboxRelay implements SmartLifecycle {

    /** Advisory lock ID shared by all instances of one service (each service has its own database). */
    static final long LOCK_KEY = 0x6F7574626F78L; // "outbox"

    private static final RowMapper<PendingEvent> PENDING_EVENT = (rs, row) -> new PendingEvent(
            rs.getObject("id", UUID.class), rs.getString("topic"), rs.getString("message_key"),
            rs.getString("event_type"), rs.getString("payload"), rs.getTimestamp("occurred_at").toInstant());

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final ProducerFactory<String, String> producerFactory;
    private final KafkaTemplate<String, String> kafka;
    private final OutboxProperties properties;
    private final Clock clock;
    private final AtomicBoolean wakeUpQueued = new AtomicBoolean();
    private ScheduledExecutorService executor;

    public OutboxRelay(DataSource dataSource, PlatformTransactionManager transactionManager,
            ProducerFactory<String, String> producerFactory, OutboxProperties properties, Clock clock) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.transaction = new TransactionTemplate(transactionManager);
        this.producerFactory = producerFactory;
        this.kafka = new KafkaTemplate<>(producerFactory);
        this.properties = properties;
        this.clock = clock;
    }

    /** Publishes one batch. Returns the number of events sent; 0 if the outbox is empty or another pod holds the lock. */
    int publishPending() {
        Integer published = transaction.execute(status -> {
            Boolean locked = jdbc.queryForObject("select pg_try_advisory_xact_lock(?)", Boolean.class, LOCK_KEY);
            if (!Boolean.TRUE.equals(locked)) {
                return 0;
            }
            List<PendingEvent> batch = jdbc.query("""
                    select id, topic, message_key, event_type, payload::text as payload, occurred_at
                    from platform.outbox where published_at is null order by seq limit ?
                    """, PENDING_EVENT, properties.batchSize());
            if (batch.isEmpty()) {
                return 0;
            }
            List<CompletableFuture<SendResult<String, String>>> sends = batch.stream().map(this::send).toList();
            awaitAll(sends);
            jdbc.batchUpdate("update platform.outbox set published_at = now() where id = ?", batch, batch.size(),
                    (statement, event) -> statement.setObject(1, event.id()));
            return batch.size();
        });
        return published == null ? 0 : published;
    }

    /**
     * Runs the relay now, on its own thread, instead of at the next poll. Wake-ups that arrive before that run starts
     * are merged into it; one that arrives during a run queues one more run, so an event committed meanwhile is not
     * left for the poll.
     */
    public void wakeUp() {
        ScheduledExecutorService current;
        synchronized (this) {
            current = executor;
        }
        if (current == null || !wakeUpQueued.compareAndSet(false, true)) {
            return;
        }
        try {
            current.execute(() -> {
                wakeUpQueued.set(false);
                drain();
            });
        } catch (RejectedExecutionException e) {
            wakeUpQueued.set(false); // stopping: the next start polls anyway
        }
    }

    /** Deletes published rows older than the retention period. Returns the number deleted. */
    int cleanup() {
        Instant cutoff = clock.instant().minus(properties.retention());
        return jdbc.update("delete from platform.outbox where published_at < ?", Timestamp.from(cutoff));
    }

    private CompletableFuture<SendResult<String, String>> send(PendingEvent event) {
        ProducerRecord<String, String> record = new ProducerRecord<>(event.topic(), event.key(), event.payload());
        record.headers()
                .add(EventHeaders.EVENT_ID, event.id().toString().getBytes(StandardCharsets.UTF_8))
                .add(EventHeaders.EVENT_TYPE, event.type().getBytes(StandardCharsets.UTF_8))
                .add(EventHeaders.OCCURRED_AT, event.occurredAt().toString().getBytes(StandardCharsets.UTF_8));
        return kafka.send(record);
    }

    private void awaitAll(List<CompletableFuture<SendResult<String, String>>> sends) {
        long deadline = System.nanoTime() + properties.sendTimeout().toNanos();
        try {
            for (CompletableFuture<SendResult<String, String>> send : sends) {
                send.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while publishing outbox events", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("Kafka did not acknowledge outbox events", e);
        }
    }

    private void drain() {
        try {
            while (publishPending() == properties.batchSize()) {
                // a full batch means more may be waiting
            }
        } catch (RuntimeException e) {
            log.warn("Outbox relay run failed; retrying in {}", properties.pollInterval(), e);
        }
    }

    private void cleanupQuietly() {
        try {
            int deleted = cleanup();
            if (deleted > 0) {
                log.debug("Deleted {} published outbox rows", deleted);
            }
        } catch (RuntimeException e) {
            log.warn("Outbox cleanup failed", e);
        }
    }

    @Override
    public synchronized void start() {
        if (executor != null) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("outbox-relay").daemon().factory());
        executor.scheduleWithFixedDelay(this::drain, 0, properties.pollInterval().toMillis(), TimeUnit.MILLISECONDS);
        long cleanupMillis = properties.cleanupInterval().toMillis();
        executor.scheduleWithFixedDelay(this::cleanupQuietly, cleanupMillis, cleanupMillis, TimeUnit.MILLISECONDS);
    }

    @Override
    public synchronized void stop() {
        if (executor == null) {
            return;
        }
        executor.shutdown();
        try {
            if (!executor.awaitTermination(properties.sendTimeout().toMillis(), TimeUnit.MILLISECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        executor = null;
        if (producerFactory instanceof DefaultKafkaProducerFactory<String, String> factory) {
            factory.destroy();
        }
    }

    @Override
    public synchronized boolean isRunning() {
        return executor != null;
    }

    private record PendingEvent(UUID id, String topic, String key, String type, String payload, Instant occurredAt) {
    }
}
