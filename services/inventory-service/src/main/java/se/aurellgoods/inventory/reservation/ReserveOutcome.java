package se.aurellgoods.inventory.reservation;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The answer to ReserveStock. */
public sealed interface ReserveOutcome {

    /** @param expiresAt null if the payment is authorized: the reservation does not expire */
    record Reserved(UUID reservationId, Instant expiresAt) implements ReserveOutcome {
    }

    record InsufficientStock(List<Shortage> shortages) implements ReserveOutcome {
    }

    /** The order ID has a reservation that does not hold these lines (any more), so there is no answer to repeat. */
    record Conflict(String reason) implements ReserveOutcome {
    }

    /** The stored answer for a call with these lines. */
    static ReserveOutcome of(Reservation reservation, Map<String, Integer> lines) {
        if (!reservation.lineMap().equals(lines)) {
            return new Conflict("order_id was used with other lines");
        }
        return switch (reservation.getStatus()) {
            case FAILED -> new InsufficientStock(List.copyOf(reservation.getShortages()));
            case RESERVED -> new Reserved(reservation.getId(), reservation.getExpiresAt());
            case COMMITTED, RELEASED, EXPIRED ->
                    new Conflict("the reservation of order_id is " + reservation.getStatus());
        };
    }
}
