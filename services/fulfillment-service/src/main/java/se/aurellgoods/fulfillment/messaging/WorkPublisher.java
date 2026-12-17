package se.aurellgoods.fulfillment.messaging;

import java.time.Duration;

import lombok.RequiredArgsConstructor;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

/**
 * Sends work items and waits for the broker's confirm, so a caller only acknowledges its own input (a Kafka record, a
 * RabbitMQ message) once the item is safely queued. Throws if the broker does not confirm in time.
 */
@Component
@RequiredArgsConstructor
public class WorkPublisher {

    static final Duration CONFIRM_TIMEOUT = Duration.ofSeconds(5);

    private final RabbitTemplate rabbit;
    private final JsonMapper json;

    /** A new item on {@code queue}; {@code messageId} is the order ID (libs/contracts/amqp). */
    public void send(String queue, String messageId, Object payload, String replyTo) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        properties.setMessageId(messageId);
        properties.setReplyTo(replyTo);
        confirmed("", queue, new Message(json.writeValueAsBytes(payload), properties));
    }

    void confirmed(String exchange, String routingKey, Message message) {
        rabbit.invoke(operations -> {
            operations.send(exchange, routingKey, message);
            operations.waitForConfirmsOrDie(CONFIRM_TIMEOUT.toMillis());
            return null;
        });
    }
}
