package se.aurellgoods.order.checkout;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.EntityManager;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import se.aurellgoods.order.order.Order;
import se.aurellgoods.order.order.OrderEvents;
import se.aurellgoods.order.order.OrderLine;
import se.aurellgoods.order.order.OrderRepository;
import se.aurellgoods.order.order.OrderView;
import se.aurellgoods.order.order.ShippingAddress;

/**
 * Creates the order and its order.placed event in one transaction (transactional outbox, CLAUDE.md §6).
 * {@code @Repository}: a duplicate order ID surfaces as Spring's DataIntegrityViolationException.
 */
@Repository
@RequiredArgsConstructor
class OrderWriter {

    private final EntityManager entityManager;
    private final OrderRepository orders;
    private final OrderEvents events;
    private final Clock clock;

    @Transactional
    OrderView create(UUID orderId, String customerId, String customerEmail, List<OrderLine> lines, String currency,
            ShippingAddress address, String returnUrl) {
        Order order = Order.placed(orderId, "SO-" + orders.nextNumber(), customerId, customerEmail, lines, currency,
                address, returnUrl, clock.instant());
        entityManager.persist(order); // insert, never merge: an existing order must not be overwritten
        entityManager.flush();
        events.placed(order);
        return OrderView.of(order);
    }
}
