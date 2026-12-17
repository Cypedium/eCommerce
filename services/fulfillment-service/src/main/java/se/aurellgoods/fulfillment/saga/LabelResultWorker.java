package se.aurellgoods.fulfillment.saga;

import java.util.UUID;

import lombok.RequiredArgsConstructor;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

import se.aurellgoods.fulfillment.messaging.PermanentFailure;
import se.aurellgoods.fulfillment.messaging.WorkQueues;
import se.aurellgoods.fulfillment.messaging.WorkRunner;
import se.aurellgoods.fulfillment.shipment.ShipmentService;

/** Consumes label.result: stores the tracking number and publishes fulfillment.shipped, once per order. */
@Component
@RequiredArgsConstructor
public class LabelResultWorker {

    static final int MAX_TRACKING = 64;
    static final int MAX_CARRIER = 40;
    static final int MAX_URL = 2000;

    private final WorkRunner runner;
    private final ShipmentService shipments;
    private final JsonMapper jsonMapper;

    public record LabelResult(String orderId, String carrier, String trackingNumber, String trackingUrl,
            String labelUrl) {
    }

    @RabbitListener(queues = WorkQueues.LABEL_RESULT)
    public void onLabelResult(Message message) {
        runner.run(message, this::record);
    }

    private void record(Message message) {
        LabelResult result = parse(message);
        // A concurrent duplicate fails on the primary key and is retried; the retry finds the shipment and stops.
        shipments.labelBooked(UUID.fromString(result.orderId()), result.carrier(), result.trackingNumber(),
                shorterThan(result.trackingUrl(), MAX_URL), shorterThan(result.labelUrl(), MAX_URL));
    }

    private LabelResult parse(Message message) {
        LabelResult result;
        try {
            result = jsonMapper.readValue(message.getBody(), LabelResult.class);
            UUID.fromString(result.orderId());
        } catch (RuntimeException e) {
            throw new PermanentFailure("malformed label.result message (" + e.getClass().getSimpleName() + ")");
        }
        if (blank(result.carrier()) || result.carrier().length() > MAX_CARRIER || blank(result.trackingNumber())
                || result.trackingNumber().length() > MAX_TRACKING) {
            throw new PermanentFailure("label.result violates its contract");
        }
        return result;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String shorterThan(String value, int max) {
        return value == null || value.length() > max ? null : value;
    }
}
