package se.aurellgoods.catalog.product;

/** A request the catalog refuses. The message is safe to show to the client. */
public class CatalogException extends RuntimeException {

    public enum Reason { NOT_FOUND, INVALID }

    public static final String EDITED_MEANWHILE = "Nothing was saved: someone else changed this product after you opened "
            + "it. Reload the page to get the latest version, then make your changes again";

    private final Reason reason;

    public CatalogException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
