package se.aurellgoods.platform.work;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * RabbitMQ work items.
 *
 * @param retryDelays waits before the second, third, … attempt; one more attempt than delays, then the dead-letter queue
 *                    (CLAUDE.md §6: three attempts, exponential backoff)
 */
@ConfigurationProperties("platform.work")
public record WorkProperties(@DefaultValue({"10s", "1m"}) List<Duration> retryDelays) {

    public WorkProperties {
        if (!retryDelays.stream().allMatch(Duration::isPositive)) {
            throw new IllegalArgumentException("platform.work.retry-delays must all be positive");
        }
    }
}
