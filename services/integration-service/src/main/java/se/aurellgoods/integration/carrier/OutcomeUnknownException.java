package se.aurellgoods.integration.carrier;

/** The request was sent, but the answer does not say whether a label was booked. */
public class OutcomeUnknownException extends RuntimeException {

    public OutcomeUnknownException(String message) {
        super(message);
    }
}
