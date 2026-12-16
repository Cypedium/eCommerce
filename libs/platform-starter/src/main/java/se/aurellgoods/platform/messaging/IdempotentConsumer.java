package se.aurellgoods.platform.messaging;

import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.Assert;

/**
 * Runs a handler at most once per (consumer, event ID). The mark is written in the caller's transaction, so if the
 * handler fails and the transaction rolls back, the event counts as unprocessed and a redelivery runs it again.
 */
public class IdempotentConsumer {

    private final JdbcTemplate jdbc;

    public IdempotentConsumer(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    /**
     * @param consumer stable name of the handler, e.g. {@code "payment-service.order-placed"}
     * @return {@code true} if the handler ran, {@code false} if this event was already processed
     */
    public boolean runOnce(String consumer, UUID eventId, Runnable handler) {
        Assert.hasText(consumer, "consumer must not be blank");
        Assert.notNull(eventId, "eventId must not be null");
        Transactions.requireActive("IdempotentConsumer.runOnce");
        int inserted = jdbc.update(
                "insert into platform.processed_event (consumer, event_id) values (?, ?) on conflict do nothing",
                consumer, eventId);
        if (inserted == 0) {
            return false;
        }
        handler.run();
        return true;
    }
}
