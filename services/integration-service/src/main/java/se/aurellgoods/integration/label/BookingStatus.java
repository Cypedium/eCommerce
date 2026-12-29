package se.aurellgoods.integration.label;

/** Where an order's label booking stands. An order without a row has no label. */
public enum BookingStatus {
    /** The carrier is being asked, or the service died while asking. */
    BOOKING,
    /** The label exists. */
    BOOKED,
    /** The carrier may have booked a label. A person must find out before anything is booked again (README). */
    UNKNOWN
}
