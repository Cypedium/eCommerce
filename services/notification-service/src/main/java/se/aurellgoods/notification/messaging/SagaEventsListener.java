package se.aurellgoods.notification.messaging;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.json.JsonMapper;

import se.aurellgoods.notification.NotificationProperties;
import se.aurellgoods.notification.email.EmailType;
import se.aurellgoods.platform.messaging.EventHeaders;
import se.aurellgoods.platform.messaging.IdempotentConsumer;
import se.aurellgoods.platform.work.WorkPublisher;

/**
 * Turns saga facts into RabbitMQ work: payment.captured queues the confirmation email, fulfillment.shipped the shipped
 * email. The work item is confirmed by RabbitMQ before the event counts as processed; if RabbitMQ is down the record is
 * retried with backoff (platform-starter's Kafka error handler). Duplicate events are skipped by event-id.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SagaEventsListener {

    private final WorkPublisher publisher;
    private final IdempotentConsumer idempotentConsumer;
    private final TransactionTemplate transaction;
    private final NotificationProperties properties;
    private final Clock clock;
    private final JsonMapper jsonMapper;

    /** The fields used from either event. payment.captured has only the order ID. */
    record Payload(String orderId, String carrier, String trackingNumber, String trackingUrl) {
    }

    private record Event(UUID id, Instant occurredAt, NotifyEmail email) {
    }

    @KafkaListener(topics = "${notification.topics.payment-captured}")
    public void onPaymentCaptured(ConsumerRecord<String, String> record) {
        queue("notification-service.payment-captured", record, EmailType.ORDER_CONFIRMED);
    }

    @KafkaListener(topics = "${notification.topics.shipped}")
    public void onShipped(ConsumerRecord<String, String> record) {
        queue("notification-service.shipped", record, EmailType.ORDER_SHIPPED);
    }

    private void queue(String consumer, ConsumerRecord<String, String> record, EmailType type) {
        Event event = parse(record, type);
        if (event == null) {
            return;
        }
        if (event.occurredAt().isBefore(clock.instant().minus(properties.maxEventAge()))) {
            log.info("No {} email for order {}: the event is older than {}", type, event.email().orderId(),
                    properties.maxEventAge());
            return;
        }
        transaction.executeWithoutResult(status -> idempotentConsumer.runOnce(consumer, event.id(),
                () -> publisher.send(NotifyEmail.QUEUE, event.email().orderId(), event.email(), null)));
    }

    /** Null for a record that violates its contract: logged without its payload and skipped. */
    private Event parse(ConsumerRecord<String, String> record, EmailType type) {
        try {
            Payload payload = jsonMapper.readValue(record.value(), Payload.class);
            String orderId = UUID.fromString(payload.orderId()).toString();
            NotifyEmail email = switch (type) {
                case ORDER_CONFIRMED -> new NotifyEmail(orderId, type, null, null, null);
                case ORDER_SHIPPED -> new NotifyEmail(orderId, type, payload.carrier(),
                        required(payload.trackingNumber()), payload.trackingUrl());
            };
            return new Event(EventHeaders.eventId(record.headers()), occurredAt(record), email);
        } catch (RuntimeException e) {
            log.warn("Skipping malformed event {}-{}@{}: {}", record.topic(), record.partition(), record.offset(),
                    e.getClass().getSimpleName());
            return null;
        }
    }

    private static String required(String trackingNumber) {
        if (trackingNumber == null || trackingNumber.isBlank()) {
            throw new IllegalArgumentException("no tracking number");
        }
        return trackingNumber;
    }

    private static Instant occurredAt(ConsumerRecord<String, String> record) {
        Header header = record.headers().lastHeader(EventHeaders.OCCURRED_AT);
        return header == null
                ? Instant.ofEpochMilli(record.timestamp())
                : Instant.parse(new String(header.value(), StandardCharsets.UTF_8));
    }
}
