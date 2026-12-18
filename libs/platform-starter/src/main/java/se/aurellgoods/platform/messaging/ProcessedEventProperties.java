package se.aurellgoods.platform.messaging;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Cleanup of {@code platform.processed_event}, the IDs {@link IdempotentConsumer} remembers.
 *
 * @param retention       how long a processed event ID is kept. A duplicate can only arrive while its record is still
 *                        in Kafka, so this must stay longer than the topics' retention (Kafka's default is 7 days).
 * @param cleanupInterval how often IDs older than {@code retention} are deleted
 * @param batchSize       rows deleted per statement, so one cleanup never holds a long lock
 */
@ConfigurationProperties("platform.processed-events")
public record ProcessedEventProperties(
        @DefaultValue("30d") Duration retention,
        @DefaultValue("1h") Duration cleanupInterval,
        @DefaultValue("10000") int batchSize) {

    public ProcessedEventProperties {
        if (retention.isNegative() || retention.isZero()) {
            throw new IllegalArgumentException("platform.processed-events.retention must be positive");
        }
        if (cleanupInterval.isNegative() || cleanupInterval.isZero()) {
            throw new IllegalArgumentException("platform.processed-events.cleanup-interval must be positive");
        }
        if (batchSize < 1) {
            throw new IllegalArgumentException("platform.processed-events.batch-size must be at least 1");
        }
    }
}
