package se.aurellgoods.integration.label;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import se.aurellgoods.integration.carrier.LabelBooker.Label;

/**
 * Records each booking before the carrier is asked, so an order never gets a second label (ADR 0014). Every method is
 * its own short transaction: none is open while the carrier answers.
 */
@Service
@RequiredArgsConstructor
public class LabelBookings {

    private final LabelBookingRepository bookings;
    private final Clock clock;

    /** Empty if the caller may now ask the carrier, otherwise the booking that is already there. */
    @Transactional
    public Optional<LabelBooking> start(UUID orderId, String carrier) {
        return bookings.startIfAbsent(orderId, carrier, clock.instant()) == 1 ? Optional.empty()
                : Optional.of(bookings.findById(orderId).orElseThrow());
    }

    @Transactional
    public LabelBooking booked(UUID orderId, Label label) {
        LabelBooking booking = bookings.findById(orderId).orElseThrow();
        booking.booked(label, clock.instant());
        return booking;
    }

    /** The carrier booked nothing, so the order may be tried again. */
    @Transactional
    public void nothingBooked(UUID orderId) {
        bookings.deleteById(orderId);
    }

    @Transactional
    public void outcomeUnknown(UUID orderId) {
        bookings.findById(orderId).orElseThrow().unknown();
    }
}
