package se.aurellgoods.integration.carrier;

/** Books shipping labels with a carrier. Every call may cost money, so an implementation never repeats one itself. */
public interface LabelBooker {

    /**
     * Books one label.
     *
     * @param request the label.request body, as it arrived. Personal data: never logged
     * @throws NotBookedException      nothing was booked, and trying again may help
     * @throws BookingRefusedException nothing was booked, and trying again will not help
     * @throws RuntimeException        anything else: a label may have been booked
     */
    Label book(byte[] request);

    /** Links are optional. */
    record Label(String trackingNumber, String trackingUrl, String labelUrl) {
    }
}
