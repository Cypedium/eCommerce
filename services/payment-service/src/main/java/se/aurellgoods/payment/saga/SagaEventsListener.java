package se.aurellgoods.payment.saga;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import se.aurellgoods.payment.payment.PaymentCreator;
import se.aurellgoods.payment.payment.PaymentLine;
import se.aurellgoods.payment.payment.PaymentProcessor;
import se.aurellgoods.payment.payment.PaymentRepository;
import se.aurellgoods.platform.messaging.EventHeaders;
import se.aurellgoods.platform.messaging.IdempotentConsumer;
import tools.jackson.databind.json.JsonMapper;

/**
 * The saga's triggers (CLAUDE.md §6): order.placed starts the payment, inventory.stock-reserved allows the capture.
 * The event is recorded in one transaction; the provider is called afterwards, in its own, by the processor.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SagaEventsListener {

    static final int MAX_LINES = 100;

    private final PaymentCreator creator;
    private final PaymentProcessor processor;
    private final PaymentRepository payments;
    private final IdempotentConsumer idempotentConsumer;
    private final TransactionTemplate transaction;
    private final JsonMapper jsonMapper;

    record Money(Long amount, String currency) {
    }

    record Line(String productId, String name, Integer quantity, Money unitPrice) {
    }

    record OrderPlaced(String orderId, String number, String customerId, List<Line> lines, Money total, String returnUrl,
            Instant placedAt) {
    }

    record StockReserved(String orderId) {
    }

    @KafkaListener(topics = "${payment.topics.order-placed}")
    public void onOrderPlaced(ConsumerRecord<String, String> record) {
        UUID eventId;
        OrderPlaced event;
        UUID orderId;
        List<PaymentLine> lines;
        try {
            eventId = EventHeaders.eventId(record.headers());
            event = jsonMapper.readValue(record.value(), OrderPlaced.class);
            orderId = UUID.fromString(event.orderId());
            lines = lines(event);
        } catch (RuntimeException e) {
            skip(record, e);
            return;
        }
        UUID paymentId = transaction.execute(status -> {
            UUID[] created = new UUID[1];
            idempotentConsumer.runOnce("payment-service.order-placed", eventId, () -> created[0] = creator.create(
                    orderId, event.number(), event.customerId(), lines, event.total().currency(), event.returnUrl(),
                    event.placedAt()));
            return created[0];
        });
        if (paymentId != null) {
            advance(paymentId);
        }
    }

    @KafkaListener(topics = "${payment.topics.stock-reserved}")
    public void onStockReserved(ConsumerRecord<String, String> record) {
        UUID eventId;
        UUID orderId;
        try {
            eventId = EventHeaders.eventId(record.headers());
            orderId = UUID.fromString(jsonMapper.readValue(record.value(), StockReserved.class).orderId());
        } catch (RuntimeException e) {
            skip(record, e);
            return;
        }
        transaction.executeWithoutResult(status ->
                idempotentConsumer.runOnce("payment-service.stock-reserved", eventId, () -> creator.stockReserved(orderId)));
        payments.findByOrderId(orderId).ifPresent(payment -> advance(payment.getId()));
    }

    /** The event is recorded; if the provider step fails now, the sweep job retries it. */
    private void advance(UUID paymentId) {
        try {
            processor.advance(paymentId);
        } catch (RuntimeException e) {
            log.warn("Payment {} not advanced yet: {}", paymentId, e.getClass().getSimpleName());
        }
    }

    /** order.placed must match its contract, and its total must equal its lines: Klarna checks the sums too. */
    private static List<PaymentLine> lines(OrderPlaced event) {
        if (event.number() == null || event.customerId() == null || event.returnUrl() == null || event.placedAt() == null
                || event.total() == null
                || event.total().amount() == null || event.total().currency() == null
                || event.lines() == null || event.lines().isEmpty() || event.lines().size() > MAX_LINES) {
            throw new IllegalArgumentException("order.placed violates the contract");
        }
        List<PaymentLine> lines = event.lines().stream().map(line -> {
            if (line.productId() == null || line.name() == null || line.quantity() == null || line.quantity() < 1
                    || line.unitPrice() == null || line.unitPrice().amount() == null || line.unitPrice().amount() < 0
                    || !event.total().currency().equals(line.unitPrice().currency())) {
                throw new IllegalArgumentException("order.placed line violates the contract");
            }
            return new PaymentLine(line.productId(), line.name(), line.quantity(), line.unitPrice().amount());
        }).toList();
        if (lines.stream().mapToLong(PaymentLine::total).sum() != event.total().amount()) {
            throw new IllegalArgumentException("order.placed total does not match its lines");
        }
        return lines;
    }

    private static void skip(ConsumerRecord<String, String> record, RuntimeException e) {
        log.warn("Skipping malformed event {}-{}@{}: {}", record.topic(), record.partition(), record.offset(),
                e.getClass().getSimpleName());
    }
}
