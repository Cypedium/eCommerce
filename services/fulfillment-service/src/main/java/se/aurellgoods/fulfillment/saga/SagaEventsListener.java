package se.aurellgoods.fulfillment.saga;

import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.json.JsonMapper;

import se.aurellgoods.fulfillment.messaging.WorkPublisher;
import se.aurellgoods.fulfillment.messaging.WorkQueues;
import se.aurellgoods.platform.messaging.EventHeaders;
import se.aurellgoods.platform.messaging.IdempotentConsumer;

/**
 * Turns saga facts into RabbitMQ work (CLAUDE.md §6): payment.captured enqueues the pick job, fulfillment.packed the
 * label request. The work item is confirmed by RabbitMQ before the event counts as processed; if RabbitMQ is down the
 * record is retried with backoff (platform-starter's Kafka error handler). Duplicate events are skipped by event-id.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SagaEventsListener {

    private final WorkPublisher publisher;
    private final LabelRequests labelRequests;
    private final IdempotentConsumer idempotentConsumer;
    private final TransactionTemplate transaction;
    private final JsonMapper jsonMapper;

    record OrderRef(String orderId) {
    }

    public record PickCommand(String orderId) {
    }

    @KafkaListener(topics = "${fulfillment.topics.payment-captured}")
    public void onPaymentCaptured(ConsumerRecord<String, String> record) {
        Event event = parse(record);
        if (event != null) {
            transaction.executeWithoutResult(status -> idempotentConsumer.runOnce(
                    "fulfillment-service.payment-captured", event.id(), () -> publisher.send(WorkQueues.PICK,
                            event.orderId().toString(), new PickCommand(event.orderId().toString()), null)));
        }
    }

    @KafkaListener(topics = "${fulfillment.topics.packed}")
    public void onPacked(ConsumerRecord<String, String> record) {
        Event event = parse(record);
        if (event != null) {
            transaction.executeWithoutResult(status -> idempotentConsumer.runOnce(
                    "fulfillment-service.label-request", event.id(), () -> labelRequests.request(event.orderId())));
        }
    }

    private record Event(UUID id, UUID orderId) {
    }

    /** Null for a record that violates its contract: logged without its payload and skipped. */
    private Event parse(ConsumerRecord<String, String> record) {
        try {
            return new Event(EventHeaders.eventId(record.headers()),
                    UUID.fromString(jsonMapper.readValue(record.value(), OrderRef.class).orderId()));
        } catch (RuntimeException e) {
            log.warn("Skipping malformed event {}-{}@{}: {}", record.topic(), record.partition(), record.offset(),
                    e.getClass().getSimpleName());
            return null;
        }
    }
}
