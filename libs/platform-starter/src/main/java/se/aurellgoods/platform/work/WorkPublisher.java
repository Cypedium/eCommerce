package se.aurellgoods.platform.work;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import tools.jackson.databind.json.JsonMapper;

/**
 * Sends work items and waits for the broker's confirm, so a caller only acknowledges its own input (a Kafka record, a
 * RabbitMQ message) once the item is safely queued. If the queue or exchange is gone (deleted by hand, for example),
 * this service's topology is declared again and the item sent once more. Throws if it still is not queued.
 *
 * <p>Needs correlated confirms, returns and mandatory sending, which {@code PlatformDefaults} turns on.
 */
@Slf4j
@RequiredArgsConstructor
public class WorkPublisher {

    static final Duration CONFIRM_TIMEOUT = Duration.ofSeconds(5);

    private final RabbitTemplate rabbit;
    private final AmqpAdmin admin;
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
        if (queued(exchange, routingKey, message)) {
            return;
        }
        log.warn("RabbitMQ did not queue a work item for {}; declaring the queues again", routingKey);
        admin.initialize();
        if (!queued(exchange, routingKey, message)) {
            throw new AmqpException("RabbitMQ did not queue the work item for " + routingKey);
        }
    }

    /** False if no queue received the message or the broker refused it. The broker returns a message before confirming it. */
    private boolean queued(String exchange, String routingKey, Message message) {
        CorrelationData correlation = new CorrelationData();
        rabbit.send(exchange, routingKey, message, correlation);
        try {
            boolean confirmed = correlation.getFuture().get(CONFIRM_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).ack();
            return confirmed && correlation.getReturned() == null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AmqpException("Interrupted while waiting for RabbitMQ's confirm", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new AmqpException("RabbitMQ did not confirm the work item for " + routingKey, e);
        }
    }
}
