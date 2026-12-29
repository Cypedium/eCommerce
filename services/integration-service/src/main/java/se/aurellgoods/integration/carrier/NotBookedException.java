package se.aurellgoods.integration.carrier;

/** The carrier certainly booked nothing, and may do so on a later attempt. */
public class NotBookedException extends RuntimeException {

    public NotBookedException(String message) {
        super(message);
    }
}
