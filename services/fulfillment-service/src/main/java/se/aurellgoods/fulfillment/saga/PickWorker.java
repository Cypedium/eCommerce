package se.aurellgoods.fulfillment.saga;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

import se.aurellgoods.fulfillment.clients.CatalogClient;
import se.aurellgoods.fulfillment.clients.OrderClient;
import se.aurellgoods.fulfillment.messaging.PermanentFailure;
import se.aurellgoods.fulfillment.messaging.WorkQueues;
import se.aurellgoods.fulfillment.messaging.WorkRunner;
import se.aurellgoods.fulfillment.pick.PickJobLine;
import se.aurellgoods.fulfillment.pick.PickJobService;
import se.aurellgoods.fulfillment.pick.ShippingAddress;

/**
 * Consumes fulfillment.pick: reads the paid order from order-service and its SKUs from catalog-service, then opens the
 * pick job. Either service being down is retried by {@link WorkRunner}. At most one job per order.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PickWorker {

    /** A capture that arrives after the order ended this way is left for an admin to refund (ADR 0004, 0006). */
    static final Set<String> ENDED_UNPAID = Set.of("CANCELLED", "PAYMENT_FAILED");

    private final WorkRunner runner;
    private final OrderClient orders;
    private final CatalogClient catalog;
    private final PickJobService pickJobs;
    private final JsonMapper jsonMapper;

    @RabbitListener(queues = WorkQueues.PICK)
    public void onPick(Message message) {
        runner.run(message, this::openPickJob);
    }

    private void openPickJob(Message message) {
        UUID orderId = orderId(message);
        OrderClient.Order order = orders.order(orderId)
                .orElseThrow(() -> new PermanentFailure("order-service does not know the order"));
        if (ENDED_UNPAID.contains(order.status())) {
            log.error("Order {} was paid but is {}: no pick job; an admin must refund it", orderId, order.status());
            return;
        }
        if (order.number() == null || order.lines() == null || order.lines().isEmpty() || !complete(order.shippingAddress())) {
            throw new PermanentFailure("the order has no lines or no shipping address");
        }
        Map<String, String> skus = catalog.skus(order.lines().stream().map(OrderClient.Line::productId).distinct().toList());
        List<PickJobLine> lines = order.lines().stream()
                .map(line -> new PickJobLine(line.productId(), skus.getOrDefault(line.productId(), ""), line.name(),
                        line.quantity()))
                .toList();
        OrderClient.Address address = order.shippingAddress();
        try {
            pickJobs.open(orderId, order.number(), lines, new ShippingAddress(address.fullName(), address.street(),
                    address.postalCode(), address.city(), address.country(), address.email(), address.phone()));
        } catch (DataIntegrityViolationException e) {
            log.info("Pick job for order {} was opened concurrently", orderId);
        }
    }

    private UUID orderId(Message message) {
        try {
            return UUID.fromString(jsonMapper.readValue(message.getBody(), SagaEventsListener.PickCommand.class).orderId());
        } catch (RuntimeException e) {
            throw new PermanentFailure("malformed fulfillment.pick message (" + e.getClass().getSimpleName() + ")");
        }
    }

    private static boolean complete(OrderClient.Address address) {
        return address != null && address.fullName() != null && address.street() != null
                && address.postalCode() != null && address.city() != null && address.country() != null
                && address.email() != null;
    }
}
