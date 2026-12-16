package se.aurellgoods.platform.messaging;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.Assert;

import tools.jackson.databind.json.JsonMapper;

/**
 * Transactional outbox (CLAUDE.md §6). Call {@link #publish} in the same transaction as the state change; the row
 * commits or rolls back with it, and {@link OutboxRelay} sends it to Kafka afterwards. No dual writes.
 */
public class Outbox {

    private final JdbcTemplate jdbc;
    private final JsonMapper jsonMapper;
    private final Clock clock;

    public Outbox(DataSource dataSource, JsonMapper jsonMapper, Clock clock) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.jsonMapper = jsonMapper;
        this.clock = clock;
    }

    /**
     * @param topic     past-tense fact, e.g. {@code order.placed}
     * @param key       aggregate ID the topic is keyed by, e.g. the orderId
     * @param eventType payload type name, sent as the {@value EventHeaders#EVENT_TYPE} header
     * @param payload   serialized to JSON
     * @return the event ID, sent as the {@value EventHeaders#EVENT_ID} header
     */
    public UUID publish(String topic, String key, String eventType, Object payload) {
        Assert.hasText(topic, "topic must not be blank");
        Assert.hasText(key, "key must not be blank");
        Assert.hasText(eventType, "eventType must not be blank");
        Assert.notNull(payload, "payload must not be null");
        Transactions.requireActive("Outbox.publish");
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into platform.outbox (id, topic, message_key, event_type, payload, occurred_at)
                values (?, ?, ?, ?, cast(? as json), ?)
                """, id, topic, key, eventType, jsonMapper.writeValueAsString(payload), Timestamp.from(clock.instant()));
        return id;
    }
}
