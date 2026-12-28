package se.aurellgoods.fulfillment.shipment;

import java.net.URI;
import java.time.Clock;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import se.aurellgoods.fulfillment.messaging.PermanentFailure;
import se.aurellgoods.fulfillment.pick.FulfillmentEvents;
import se.aurellgoods.fulfillment.pick.PickJob;
import se.aurellgoods.fulfillment.pick.PickJobRepository;
import se.aurellgoods.fulfillment.pick.PickJobStatus;

/** Stores the carrier's label and publishes fulfillment.shipped in the same transaction (outbox). */
@Slf4j
@Service
@RequiredArgsConstructor
public class ShipmentService {

    private final PickJobRepository jobs;
    private final ShipmentRepository shipments;
    private final FulfillmentEvents events;
    private final Clock clock;

    /**
     * False if the order already shipped. The pick job is locked first, so of two concurrent results only one ships the
     * order. Links that are not https are dropped.
     */
    @Transactional
    public boolean labelBooked(UUID orderId, String carrier, String trackingNumber, String trackingUrl, String labelUrl) {
        PickJob job = jobs.lockByOrderId(orderId).orElseThrow(() -> new PermanentFailure("no pick job for the order"));
        if (job.getStatus() != PickJobStatus.PACKED) {
            throw new PermanentFailure("the order is not packed");
        }
        if (shipments.existsById(orderId)) {
            return false;
        }
        Shipment shipment = shipments.saveAndFlush(Shipment.of(orderId, job.getId(), carrier, trackingNumber,
                https(trackingUrl), https(labelUrl), clock.instant()));
        events.shipped(shipment);
        log.info("Order {} shipped with {} {}", orderId, carrier, trackingNumber);
        return true;
    }

    private static String https(String url) {
        if (url == null) {
            return null;
        }
        try {
            URI uri = URI.create(url);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null ? url : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
