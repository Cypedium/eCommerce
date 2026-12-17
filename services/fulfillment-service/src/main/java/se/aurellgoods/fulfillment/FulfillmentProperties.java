package se.aurellgoods.fulfillment;

import java.net.URI;
import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * fulfillment-service settings (application.yml).
 *
 * @param orderServiceUrl   order-service, for the order's lines and shipping address
 * @param catalogGraphqlUrl catalog-service, for the SKUs
 * @param retryDelays       waits before the second, third, … attempt of a RabbitMQ work item; one more attempt than
 *                          delays, then the dead-letter queue (CLAUDE.md §6: three attempts, exponential backoff)
 * @param carrierSimulator  answer label.request locally with a made-up tracking number (ADR 0006); never in a cluster
 * @param topics            Kafka topics
 */
@ConfigurationProperties("fulfillment")
public record FulfillmentProperties(
        URI orderServiceUrl,
        URI catalogGraphqlUrl,
        @DefaultValue({"10s", "1m"}) List<Duration> retryDelays,
        @DefaultValue("false") boolean carrierSimulator,
        Topics topics) {

    public record Topics(String paymentCaptured, String packed) {
    }
}
