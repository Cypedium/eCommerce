package se.aurellgoods.fulfillment;

import java.net.URI;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * fulfillment-service settings (application.yml).
 *
 * @param orderServiceUrl   order-service, for the order's lines and shipping address
 * @param catalogGraphqlUrl catalog-service, for the SKUs
 * @param topics            Kafka topics
 */
@ConfigurationProperties("fulfillment")
public record FulfillmentProperties(
        URI orderServiceUrl,
        URI catalogGraphqlUrl,
        Topics topics) {

    public record Topics(String paymentCaptured, String packed) {
    }
}
