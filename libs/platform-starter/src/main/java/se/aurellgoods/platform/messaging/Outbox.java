package se.aurellgoods.platform.messaging;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.Assert;

import tools.jackson.databind.json.JsonMapper;

/**
 * Transactional outbox (CLAUDE.md §6). Call {@link #publish} in the same transaction as the state change; the row
 * commits or rolls back with it, and {@link OutboxRelay} sends it to Kafka afterwards. No dual writes.
 *
 * <p>When a transaction that published commits, {@code afterCommit} runs once (the relay's wake-up), so the event is
 * sent at once instead of at the relay's next poll. A rolled-back transaction wakes nothing.
 */
public class Outbox {

    private final JdbcTemplate jdbc;
    private final JsonMapper jsonMapper;
    private final Clock clock;
    private final Runnable afterCommit;

    public Outbox(DataSource dataSource, JsonMapper jsonMapper, Clock clock, Runnable afterCommit) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.jsonMapper = jsonMapper;
        this.clock = clock;
        this.afterCommit = afterCommit;
    }

    public Outbox(DataSource dataSource, JsonMapper jsonMapper, Clock clock) {
        this(dataSource, jsonMapper, clock, () -> { });
    }

    /** Publishes an event that occurs now, by this pod's clock. */
    public UUID publish(String topic, String key, String eventType, Object payload) {
        return publish(topic, key, eventType, payload, clock.instant());
    }

    /**
     * For events whose consumers compare {@code occurred-at} to find the newest: pods' clocks differ, so the caller must
     * supply a time that increases with every event of the same key.
     *
     * @param topic     past-tense fact, e.g. {@code order.placed}
     * @param key       aggregate ID the topic is keyed by, e.g. the orderId
     * @param eventType payload type name, sent as the {@value EventHeaders#EVENT_TYPE} header
     * @param payload   serialized to JSON
     * @param occurredAt sent as the {@value EventHeaders#OCCURRED_AT} header
     * @return the event ID, sent as the {@value EventHeaders#EVENT_ID} header
     */
    public UUID publish(String topic, String key, String eventType, Object payload, Instant occurredAt) {
        Assert.hasText(topic, "topic must not be blank");
        Assert.hasText(key, "key must not be blank");
        Assert.hasText(eventType, "eventType must not be blank");
        Assert.notNull(payload, "payload must not be null");
        Assert.notNull(occurredAt, "occurredAt must not be null");
        Transactions.requireActive("Outbox.publish");
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into platform.outbox (id, topic, message_key, event_type, payload, occurred_at)
                values (?, ?, ?, ?, cast(? as json), ?)
                """, id, topic, key, eventType, jsonMapper.writeValueAsString(payload), Timestamp.from(occurredAt));
        wakeAfterCommit();
        return id;
    }

    /**
     * Registers the wake-up once per transaction, however many events it publishes. Looks only at the current
     * transaction's synchronizations, which Spring suspends for a nested REQUIRES_NEW, so each commit wakes the relay.
     */
    private void wakeAfterCommit() {
        boolean registered = TransactionSynchronizationManager.getSynchronizations().stream()
                .anyMatch(sync -> sync instanceof WakeUp wakeUp && wakeUp.outbox() == this);
        if (!registered) {
            TransactionSynchronizationManager.registerSynchronization(new WakeUp(this));
        }
    }

    private record WakeUp(Outbox outbox) implements TransactionSynchronization {
        @Override
        public void afterCommit() {
            outbox.afterCommit.run();
        }
    }
}
