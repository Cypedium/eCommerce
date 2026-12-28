package se.aurellgoods.order.saga;

import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import se.aurellgoods.order.order.OrderStatus;
import se.aurellgoods.platform.messaging.EventHeaders;
import se.aurellgoods.platform.messaging.IdempotentConsumer;
import tools.jackson.databind.json.JsonMapper;

/**
 * The saga's facts from the other services (libs/contracts/events). Duplicates are skipped by event ID; malformed
 * events are logged without their payload and skipped, so the partition keeps moving.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SagaEventsListener {

    static final String CONSUMER_PREFIX = "order-service.";

    private final OrderSaga saga;
    private final IdempotentConsumer idempotentConsumer;
    private final JsonMapper jsonMapper;

    record SagaEvent(String orderId, String trackingNumber, String trackingUrl) {
    }

    @KafkaListener(topics = "${order.topics.reservation-failed}")
    @Transactional
    public void onReservationFailed(ConsumerRecord<String, String> record) {
        handle(record, event -> saga.advance(orderId(event), OrderStatus.CANCELLED, "Not enough stock."));
    }

    @KafkaListener(topics = "${order.topics.payment-authorized}")
    @Transactional
    public void onPaymentAuthorized(ConsumerRecord<String, String> record) {
        handle(record, event -> saga.paymentAuthorized(orderId(event)));
    }

    @KafkaListener(topics = "${order.topics.payment-captured}")
    @Transactional
    public void onPaymentCaptured(ConsumerRecord<String, String> record) {
        handle(record, event -> saga.advance(orderId(event), OrderStatus.PAYMENT_CAPTURED, null));
    }

    @KafkaListener(topics = "${order.topics.payment-failed}")
    @Transactional
    public void onPaymentFailed(ConsumerRecord<String, String> record) {
        handle(record, event -> saga.advance(orderId(event), OrderStatus.PAYMENT_FAILED, "The payment did not go through."));
    }

    @KafkaListener(topics = "${order.topics.packed}")
    @Transactional
    public void onPacked(ConsumerRecord<String, String> record) {
        handle(record, event -> saga.advance(orderId(event), OrderStatus.PACKED, null));
    }

    @KafkaListener(topics = "${order.topics.shipped}")
    @Transactional
    public void onShipped(ConsumerRecord<String, String> record) {
        handle(record, event -> event.trackingNumber() != null && !event.trackingNumber().isBlank()
                        && event.trackingNumber().length() <= OrderSaga.MAX_TRACKING_NUMBER,
                event -> saga.ship(orderId(event), event.trackingNumber(), event.trackingUrl()));
    }

    private void handle(ConsumerRecord<String, String> record, Consumer<SagaEvent> action) {
        handle(record, event -> true, action);
    }

    /** Everything is checked before the event is recorded as processed, so a bad event never rolls anything back. */
    private void handle(ConsumerRecord<String, String> record, Predicate<SagaEvent> valid, Consumer<SagaEvent> action) {
        UUID eventId;
        SagaEvent event;
        try {
            eventId = EventHeaders.eventId(record.headers());
            event = jsonMapper.readValue(record.value(), SagaEvent.class);
            orderId(event);
            if (!valid.test(event)) {
                throw new IllegalArgumentException("Event violates the contract");
            }
        } catch (RuntimeException e) {
            skip(record, e);
            return;
        }
        idempotentConsumer.runOnce(CONSUMER_PREFIX + record.topic(), eventId, () -> action.accept(event));
    }

    /** Order IDs are UUIDs; anything else cannot be one of ours. */
    private static UUID orderId(SagaEvent event) {
        if (event == null || event.orderId() == null) {
            throw new IllegalArgumentException("Event without orderId");
        }
        return UUID.fromString(event.orderId());
    }

    private static void skip(ConsumerRecord<String, String> record, RuntimeException e) {
        log.warn("Skipping malformed event {}-{}@{}: {}", record.topic(), record.partition(), record.offset(),
                e.getClass().getSimpleName());
    }
}
