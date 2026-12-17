package se.aurellgoods.inventory.reservation;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The answer to ReserveStock. */
public sealed interface ReserveOutcome {

    record Reserved(UUID reservationId, Instant expiresAt) implements ReserveOutcome {
    }

    record InsufficientStock(List<Shortage> shortages) implements ReserveOutcome {
    }

    static ReserveOutcome of(Reservation reservation) {
        return reservation.getStatus() == ReservationStatus.FAILED
                ? new InsufficientStock(List.copyOf(reservation.getShortages()))
                : new Reserved(reservation.getId(), reservation.getExpiresAt());
    }
}
