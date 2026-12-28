package se.aurellgoods.order.saga;

import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import se.aurellgoods.order.order.Order;
import se.aurellgoods.order.order.OrderRepository;
import se.aurellgoods.order.order.OrderStatus;

/**
 * Moves orders through the choreographed saga (CLAUDE.md §6) as the other services report back. Each step locks the
 * order row, and a step that is stale or repeated changes nothing.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderSaga {

    static final int MAX_TRACKING_NUMBER = 64;
    static final int MAX_TRACKING_URL = 2000;

    private final OrderRepository orders;
    private final Clock clock;

    /** Returns false if the order is unknown or the step does not apply to its current status. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean advance(UUID orderId, OrderStatus next, String detail) {
        Optional<Order> found = orders.lockById(orderId);
        if (found.isEmpty()) {
            log.info("No order {} for step {}; ignored", orderId, next);
            return false;
        }
        Order order = found.get();
        boolean moved = order.moveTo(next, detail, clock.instant());
        if (!moved) {
            if (next == OrderStatus.PAYMENT_CAPTURED && order.getStatus() == OrderStatus.CANCELLED) {
                log.error("Order {} was paid after it was cancelled; it needs a refund", orderId);
            } else {
                log.info("Order {} is {}; step {} ignored", orderId, order.getStatus(), next);
            }
        }
        return moved;
    }

    /** Not a status of its own: it only stops the timeout until the payment is captured or fails. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void paymentAuthorized(UUID orderId) {
        boolean noted = orders.lockById(orderId).map(order -> order.paymentAuthorized(clock.instant())).orElse(false);
        if (!noted) {
            log.info("Order {} is unknown or no longer waiting for payment; authorization ignored", orderId);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean ship(UUID orderId, String trackingNumber, String trackingUrl) {
        boolean moved = advance(orderId, OrderStatus.SHIPPED, null);
        if (moved) {
            orders.lockById(orderId).ifPresent(order -> order.ship(trackingNumber, safeTrackingUrl(trackingUrl)));
        }
        return moved;
    }

    /** Orders whose shopper has not approved the payment in time; locked for the caller's transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<UUID> cancelTimedOut(java.time.Duration timeout, int limit) {
        List<UUID> timedOut = orders.claimTimedOut(clock.instant().minus(timeout), limit);
        timedOut.forEach(orderId -> advance(orderId, OrderStatus.CANCELLED, "Payment was not completed in time."));
        return timedOut;
    }

    /** Shown to the shopper as a link: https only, otherwise left out. */
    static String safeTrackingUrl(String url) {
        if (url == null || url.length() > MAX_TRACKING_URL) {
            return null;
        }
        try {
            URI uri = new URI(url);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null ? url : null;
        } catch (java.net.URISyntaxException e) {
            return null;
        }
    }
}
