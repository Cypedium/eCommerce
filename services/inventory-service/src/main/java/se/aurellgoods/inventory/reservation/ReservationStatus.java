package se.aurellgoods.inventory.reservation;

public enum ReservationStatus {
    /** Holding stock until it expires, is released, or the payment is captured. */
    RESERVED,
    /** Not enough stock; nothing was held. */
    FAILED,
    /** Released by order-service or by a failed payment. */
    RELEASED,
    /** Released because the payment was not captured in time. */
    EXPIRED,
    /** Payment captured: the units are sold. */
    COMMITTED
}
