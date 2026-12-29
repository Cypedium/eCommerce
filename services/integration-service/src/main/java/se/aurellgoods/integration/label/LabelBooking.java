package se.aurellgoods.integration.label;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import se.aurellgoods.integration.carrier.LabelBooker.Label;

/** The one label booking of an order. Holds no address. */
@Entity
@Table(name = "label_booking")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LabelBooking {

    @Id
    @Column(name = "order_id")
    private UUID orderId;

    @Enumerated(EnumType.STRING)
    private BookingStatus status;

    private String carrier;

    @Column(name = "tracking_number")
    private String trackingNumber;

    @Column(name = "tracking_url")
    private String trackingUrl;

    @Column(name = "label_url")
    private String labelUrl;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "booked_at")
    private Instant bookedAt;

    void booked(Label label, Instant now) {
        status = BookingStatus.BOOKED;
        trackingNumber = label.trackingNumber();
        trackingUrl = label.trackingUrl();
        labelUrl = label.labelUrl();
        bookedAt = now;
    }

    void unknown() {
        status = BookingStatus.UNKNOWN;
    }
}
