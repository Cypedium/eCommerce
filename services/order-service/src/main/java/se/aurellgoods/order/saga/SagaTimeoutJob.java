package se.aurellgoods.order.saga;

import java.util.List;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import se.aurellgoods.order.OrderProperties;
import se.aurellgoods.order.checkout.InventoryClient;
import se.aurellgoods.order.clients.DependencyUnavailableException;

/**
 * CLAUDE.md §6: an order stuck waiting for payment for more than 15 minutes is cancelled and its stock released,
 * unless the shopper has approved the payment (payment.authorized): then payment-service finishes it.
 * Runs in every pod; {@code for update skip locked} shares the work. inventory-service also expires the reservation
 * on its own, so a failed release here is only logged.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SagaTimeoutJob {

    static final int BATCH = 100;

    private final OrderSaga saga;
    private final InventoryClient inventory;
    private final OrderProperties properties;
    private final TransactionTemplate transaction;

    @Scheduled(fixedDelayString = "${order.timeout-interval:30s}", initialDelayString = "${order.timeout-interval:30s}")
    public void cancelTimedOut() {
        List<UUID> cancelled;
        do {
            cancelled = transaction.execute(status -> saga.cancelTimedOut(properties.sagaTimeout(), BATCH));
            cancelled.forEach(this::release);
        } while (cancelled.size() == BATCH);
    }

    private void release(UUID orderId) {
        try {
            inventory.release(orderId, "order timed out");
        } catch (DependencyUnavailableException e) {
            log.warn("Order {} cancelled; its reservation will expire in inventory-service instead", orderId);
        }
    }
}
