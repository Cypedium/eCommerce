package se.aurellgoods.notification;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * notification-service settings (application.yml).
 *
 * @param orderServiceUrl order-service, for the order an email is about
 * @param storefrontUrl   the shop's public address, for the link to the order
 * @param from            sender of every email
 * @param maxEventAge     older events send no email, so a new consumer group does not email about old orders
 * @param topics          Kafka topics
 */
@ConfigurationProperties("notification")
public record NotificationProperties(
        URI orderServiceUrl,
        URI storefrontUrl,
        String from,
        @DefaultValue("24h") Duration maxEventAge,
        Topics topics) {

    public record Topics(String paymentCaptured, String shipped) {
    }
}
