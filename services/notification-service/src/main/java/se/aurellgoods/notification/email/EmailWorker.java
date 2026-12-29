package se.aurellgoods.notification.email;

import java.util.Set;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

import se.aurellgoods.notification.clients.OrderClient;
import se.aurellgoods.notification.messaging.NotifyEmail;
import se.aurellgoods.platform.work.PermanentFailure;
import se.aurellgoods.platform.work.WorkRunner;

/**
 * Consumes notify.email: reads the order from order-service, fills in the template and sends the email once. If
 * order-service or the mail server is down, {@link WorkRunner} retries.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EmailWorker {

    /** A capture that arrives after the order ended this way is left for an admin to refund (ADR 0004). */
    private static final Set<String> ENDED_UNPAID = Set.of("CANCELLED", "PAYMENT_FAILED");

    private final WorkRunner runner;
    private final OrderClient orders;
    private final EmailTemplates templates;
    private final EmailSender sender;
    private final DeliveryLog deliveries;
    private final JsonMapper jsonMapper;

    @RabbitListener(queues = NotifyEmail.QUEUE)
    public void onNotifyEmail(Message message) {
        runner.run(message, this::sendEmail);
    }

    private void sendEmail(Message message) {
        NotifyEmail request = parse(message);
        UUID orderId = UUID.fromString(request.orderId());
        OrderClient.Order order = orders.order(orderId)
                .orElseThrow(() -> new PermanentFailure("order-service does not know the order"));
        if (request.type() == EmailType.ORDER_CONFIRMED && ENDED_UNPAID.contains(order.status())) {
            log.error("Order {} was paid but is {}: no confirmation email; an admin must refund it", orderId,
                    order.status());
            return;
        }
        if (!order.complete()) {
            throw new PermanentFailure("the order lacks a field the email needs");
        }
        EmailTemplates.Email email = templates.render(order, request);
        if (deliveries.sendOnce(orderId, request.type(), () -> sender.send(order.customerEmail(), email))) {
            log.info("Sent {} email for order {}", request.type(), orderId);
        } else {
            log.info("{} email for order {} was already sent", request.type(), orderId);
        }
    }

    private NotifyEmail parse(Message message) {
        NotifyEmail request;
        try {
            request = jsonMapper.readValue(message.getBody(), NotifyEmail.class);
            UUID.fromString(request.orderId());
        } catch (RuntimeException e) {
            throw new PermanentFailure("malformed notify.email message (" + e.getClass().getSimpleName() + ")");
        }
        if (request.type() == null || request.type() == EmailType.ORDER_SHIPPED && request.trackingNumber() == null) {
            throw new PermanentFailure("notify.email violates its contract");
        }
        return request;
    }
}
