package se.aurellgoods.fulfillment.shipment;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** The carrier's label for a packed order (FUL-2): one per order. */
@Entity
@Table(name = "shipment")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Shipment {

    @Id
    @Column(name = "order_id")
    private UUID orderId;

    @Column(name = "pick_job_id")
    private UUID pickJobId;

    private String carrier;

    @Column(name = "tracking_number")
    private String trackingNumber;

    @Column(name = "tracking_url")
    private String trackingUrl;

    @Column(name = "label_url")
    private String labelUrl;

    @Column(name = "shipped_at")
    private Instant shippedAt;

    static Shipment of(UUID orderId, UUID pickJobId, String carrier, String trackingNumber, String trackingUrl,
            String labelUrl, Instant now) {
        Shipment shipment = new Shipment();
        shipment.orderId = orderId;
        shipment.pickJobId = pickJobId;
        shipment.carrier = carrier;
        shipment.trackingNumber = trackingNumber;
        shipment.trackingUrl = trackingUrl;
        shipment.labelUrl = labelUrl;
        shipment.shippedAt = now;
        return shipment;
    }
}
