package se.aurellgoods.fulfillment.pick;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.annotation.JsonInclude;

import se.aurellgoods.fulfillment.shipment.Shipment;
import se.aurellgoods.platform.messaging.Outbox;

/** fulfillment-service's Kafka facts, in the caller's transaction (libs/contracts/events/fulfillment.*.v1.schema.json). */
@Component
@RequiredArgsConstructor
public class FulfillmentEvents {

    public static final String PACKED = "fulfillment.packed";
    public static final String SHIPPED = "fulfillment.shipped";

    private final Outbox outbox;

    record OrderPacked(String orderId, String pickJobId, String packedAt) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record OrderShipped(String orderId, String trackingNumber, String trackingUrl, String carrier, String shippedAt) {
    }

    void packed(PickJob job) {
        outbox.publish(PACKED, job.getOrderId().toString(), "OrderPacked", new OrderPacked(job.getOrderId().toString(),
                job.getId().toString(), job.getPackedAt().toString()));
    }

    public void shipped(Shipment shipment) {
        outbox.publish(SHIPPED, shipment.getOrderId().toString(), "OrderShipped", new OrderShipped(
                shipment.getOrderId().toString(), shipment.getTrackingNumber(), shipment.getTrackingUrl(),
                shipment.getCarrier(), shipment.getShippedAt().toString()));
    }
}
