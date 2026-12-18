package se.aurellgoods.platform.messaging;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import lombok.extern.slf4j.Slf4j;

import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Deletes processed event IDs older than the retention period, so {@code platform.processed_event} stops growing.
 * Runs in every pod: deletes are idempotent, and each statement removes at most one batch, so pods never block each
 * other for long.
 */
@Slf4j
public class ProcessedEventCleanup implements SmartLifecycle {

    private final JdbcTemplate jdbc;
    private final ProcessedEventProperties properties;
    private final Clock clock;
    private ScheduledExecutorService executor;

    public ProcessedEventCleanup(DataSource dataSource, ProcessedEventProperties properties, Clock clock) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.properties = properties;
        this.clock = clock;
    }

    /** Deletes every expired ID, one batch per statement. Returns the number deleted. */
    int cleanup() {
        Timestamp cutoff = Timestamp.from(clock.instant().minus(properties.retention()));
        int total = 0;
        int deleted;
        do {
            deleted = jdbc.update("""
                    delete from platform.processed_event
                    where (consumer, event_id) in (
                        select consumer, event_id from platform.processed_event where processed_at < ? limit ?)
                    """, cutoff, properties.batchSize());
            total += deleted;
        } while (deleted == properties.batchSize());
        return total;
    }

    private void cleanupQuietly() {
        try {
            int deleted = cleanup();
            if (deleted > 0) {
                log.debug("Deleted {} processed event IDs older than {}", deleted, properties.retention());
            }
        } catch (RuntimeException e) {
            log.warn("Processed event cleanup failed; retrying in {}", properties.cleanupInterval(), e);
        }
    }

    @Override
    public synchronized void start() {
        if (executor != null) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().name("processed-event-cleanup").daemon().factory());
        long interval = properties.cleanupInterval().toMillis();
        executor.scheduleWithFixedDelay(this::cleanupQuietly, interval, interval, TimeUnit.MILLISECONDS);
    }

    @Override
    public synchronized void stop() {
        if (executor == null) {
            return;
        }
        executor.shutdownNow();
        executor = null;
    }

    @Override
    public synchronized boolean isRunning() {
        return executor != null;
    }
}
