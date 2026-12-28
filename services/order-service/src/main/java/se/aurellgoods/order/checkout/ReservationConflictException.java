package se.aurellgoods.order.checkout;

/**
 * inventory-service has a reservation for this order ID, but not one this checkout can use: it is no longer active, or
 * it holds other lines. A new attempt needs a new Idempotency-Key.
 */
public class ReservationConflictException extends RuntimeException {

    public ReservationConflictException(Throwable cause) {
        super("The order ID's reservation cannot be used again", cause);
    }
}
