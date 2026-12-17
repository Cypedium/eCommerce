package se.aurellgoods.order.order;

import java.util.List;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Component;

import se.aurellgoods.order.catalog.Money;
import se.aurellgoods.platform.messaging.Outbox;

/** order-service's Kafka facts, written to the outbox in the caller's transaction (libs/contracts/events/order.*). */
@Component
@RequiredArgsConstructor
public class OrderEvents {

    public static final String ORDER_PLACED = "order.placed";

    private final Outbox outbox;

    record Line(String productId, String name, int quantity, Money unitPrice) {
    }

    /** No address or email: personal data stays in order-service (ADR 0004). */
    record OrderPlaced(String orderId, String number, String customerId, List<Line> lines, Money total,
            String returnUrl, String placedAt) {
    }

    public void placed(Order order) {
        outbox.publish(ORDER_PLACED, order.getId().toString(), "OrderPlaced", new OrderPlaced(
                order.getId().toString(), order.getNumber(), order.getCustomerId(),
                order.getLines().stream().map(line -> new Line(line.getProductId(), line.getName(), line.getQuantity(),
                        new Money(line.getUnitAmount(), order.getCurrency()))).toList(),
                new Money(order.getTotalAmount(), order.getCurrency()), order.getReturnUrl(),
                order.getCreatedAt().toString()));
    }
}
