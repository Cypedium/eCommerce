package se.aurellgoods.fulfillment;

import java.net.URI;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * fulfillment-service settings (application.yml).
 *
 * @param orderServiceUrl   order-service, for the order's lines and shipping address
 * @param catalogGraphqlUrl catalog-service, for the SKUs
 * @param carrierSimulator  answer label.request locally with a made-up tracking number (ADR 0006); never in a cluster
 * @param topics            Kafka topics
 */
@ConfigurationProperties("fulfillment")
public record FulfillmentProperties(
        URI orderServiceUrl,
        URI catalogGraphqlUrl,
        @DefaultValue("false") boolean carrierSimulator,
        Topics topics) {

    public record Topics(String paymentCaptured, String packed) {
    }
}
