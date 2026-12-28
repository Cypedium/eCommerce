package se.aurellgoods.inventory.payment;

import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import se.aurellgoods.inventory.reservation.ReservationService;
import se.aurellgoods.platform.messaging.EventHeaders;
import se.aurellgoods.platform.messaging.IdempotentConsumer;
import tools.jackson.databind.json.JsonMapper;

/**
 * The saga's payment outcomes (libs/contracts/events/payment.*.v1.schema.json): an authorized payment keeps the
 * reservation from expiring; a captured one sells the reserved units; a failed one releases them (compensation, within
 * the 30 s the PRD allows).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PaymentEventsListener {

    static final String AUTHORIZED_CONSUMER = "inventory-service.payment-authorized";
    static final String CAPTURED_CONSUMER = "inventory-service.payment-captured";
    static final String FAILED_CONSUMER = "inventory-service.payment-failed";

    private final ReservationService reservations;
    private final IdempotentConsumer idempotentConsumer;
    private final JsonMapper jsonMapper;

    record PaymentEvent(String orderId) {
    }

    @KafkaListener(topics = "${inventory.topics.payment-authorized}")
    @Transactional
    public void onAuthorized(ConsumerRecord<String, String> record) {
        handle(record, AUTHORIZED_CONSUMER, reservations::hold);
    }

    @KafkaListener(topics = "${inventory.topics.payment-captured}")
    @Transactional
    public void onCaptured(ConsumerRecord<String, String> record) {
        handle(record, CAPTURED_CONSUMER, orderId -> reservations.commit(orderId));
    }

    @KafkaListener(topics = "${inventory.topics.payment-failed}")
    @Transactional
    public void onFailed(ConsumerRecord<String, String> record) {
        handle(record, FAILED_CONSUMER, orderId -> reservations.release(orderId, "payment failed"));
    }

    private void handle(ConsumerRecord<String, String> record, String consumer, java.util.function.Consumer<String> action) {
        UUID eventId;
        String orderId;
        try {
            eventId = EventHeaders.eventId(record.headers());
            PaymentEvent event = jsonMapper.readValue(record.value(), PaymentEvent.class);
            if (event.orderId() == null || event.orderId().isBlank()) {
                throw new IllegalArgumentException("Payment event violates the contract");
            }
            orderId = event.orderId();
        } catch (RuntimeException e) {
            // Never parses, so retrying would block the partition. The payload is not logged.
            log.warn("Skipping malformed payment event {}-{}@{}: {}", record.topic(), record.partition(), record.offset(),
                    e.getClass().getSimpleName());
            return;
        }
        idempotentConsumer.runOnce(consumer, eventId, () -> action.accept(orderId));
    }
}
