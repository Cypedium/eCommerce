package se.aurellgoods.platform.messaging;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param enabled         turn the outbox and relay off, e.g. in a service that never publishes
 * @param pollInterval    pause between relay runs when the outbox is empty
 * @param batchSize       rows published per transaction
 * @param sendTimeout     how long to wait for Kafka to acknowledge a batch before rolling back and retrying
 * @param retention       how long published rows are kept (for debugging) before deletion
 * @param cleanupInterval how often published rows older than {@code retention} are deleted
 */
@ConfigurationProperties("platform.outbox")
public record OutboxProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("500ms") Duration pollInterval,
        @DefaultValue("100") int batchSize,
        @DefaultValue("10s") Duration sendTimeout,
        @DefaultValue("7d") Duration retention,
        @DefaultValue("1h") Duration cleanupInterval) {
}
