package se.aurellgoods.integration.carrier;

/** The carrier refused the request, for example because of the address. The same request will be refused again. */
public class BookingRefusedException extends RuntimeException {

    public BookingRefusedException(String message) {
        super(message);
    }
}
