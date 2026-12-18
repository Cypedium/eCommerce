package se.aurellgoods.platform.messaging;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Backoff between attempts when a Kafka listener throws. Keep {@code maxInterval} well below the consumer's
 * {@code max.poll.interval.ms} (5 min by default): the listener thread waits between attempts, and a longer wait makes
 * Kafka move the partition to another pod.
 *
 * @param initialInterval wait before the second attempt
 * @param multiplier      factor applied to the wait after each failure
 * @param maxInterval     longest wait between two attempts
 */
@ConfigurationProperties("platform.kafka.retry")
public record KafkaRetryProperties(
        @DefaultValue("1s") Duration initialInterval,
        @DefaultValue("2.0") double multiplier,
        @DefaultValue("1m") Duration maxInterval) {

    public KafkaRetryProperties {
        if (!initialInterval.isPositive()) {
            throw new IllegalArgumentException("platform.kafka.retry.initial-interval must be positive");
        }
        if (multiplier < 1) {
            throw new IllegalArgumentException("platform.kafka.retry.multiplier must be at least 1");
        }
        if (maxInterval.compareTo(initialInterval) < 0) {
            throw new IllegalArgumentException("platform.kafka.retry.max-interval must not be below initial-interval");
        }
    }
}
