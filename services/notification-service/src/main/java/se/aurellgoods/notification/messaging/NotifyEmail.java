package se.aurellgoods.notification.messaging;

import com.fasterxml.jackson.annotation.JsonInclude;

import se.aurellgoods.notification.email.EmailType;

/**
 * Work item on {@code notify.email} (libs/contracts/amqp/notify.email.v1.schema.json). Carries no personal data: the
 * worker reads the address from order-service. The tracking fields are only set for {@link EmailType#ORDER_SHIPPED}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record NotifyEmail(String orderId, EmailType type, String carrier, String trackingNumber, String trackingUrl) {

    public static final String QUEUE = "notify.email";
}
