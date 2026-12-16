package se.aurellgoods.catalog.product;

/** A request the catalog refuses. The message is safe to show to the client. */
public class CatalogException extends RuntimeException {

    public enum Reason { NOT_FOUND, INVALID }

    private final Reason reason;

    public CatalogException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
