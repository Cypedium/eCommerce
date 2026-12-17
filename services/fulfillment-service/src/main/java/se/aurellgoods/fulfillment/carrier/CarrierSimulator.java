package se.aurellgoods.fulfillment.carrier;

import java.security.SecureRandom;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;

import tools.jackson.databind.json.JsonMapper;

import se.aurellgoods.fulfillment.messaging.PermanentFailure;
import se.aurellgoods.fulfillment.messaging.WorkPublisher;
import se.aurellgoods.fulfillment.messaging.WorkQueues;
import se.aurellgoods.fulfillment.messaging.WorkRunner;
import se.aurellgoods.fulfillment.saga.LabelRequests;
import se.aurellgoods.fulfillment.saga.LabelResultWorker;

/**
 * Local stand-in for integration-service and the PostNord sandbox (ADR 0006): answers every label.request with a
 * made-up tracking number on the reply-to queue. Only with fulfillment.carrier-simulator=true.
 */
@Slf4j
@RequiredArgsConstructor
public class CarrierSimulator {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final WorkRunner runner;
    private final WorkPublisher publisher;
    private final JsonMapper jsonMapper;

    @RabbitListener(queues = WorkQueues.LABEL_REQUEST)
    public void onLabelRequest(Message message) {
        runner.run(message, this::bookLabel);
    }

    private void bookLabel(Message message) {
        UUID orderId;
        try {
            orderId = UUID.fromString(jsonMapper.readValue(message.getBody(), LabelRequests.LabelRequest.class).orderId());
        } catch (RuntimeException e) {
            throw new PermanentFailure("malformed label.request message (" + e.getClass().getSimpleName() + ")");
        }
        String replyTo = message.getMessageProperties().getReplyTo();
        String trackingNumber = "PN%09dSE".formatted(RANDOM.nextInt(1_000_000_000));
        publisher.send(replyTo == null ? WorkQueues.LABEL_RESULT : replyTo, orderId.toString(),
                new LabelResultWorker.LabelResult(orderId.toString(), LabelRequests.CARRIER, trackingNumber, null, null),
                null);
        log.info("Simulated {} label {} for order {}", LabelRequests.CARRIER, trackingNumber, orderId);
    }
}
