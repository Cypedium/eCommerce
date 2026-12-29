package se.aurellgoods.catalog.product;

import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Base64;

import se.aurellgoods.catalog.product.CatalogException.Reason;

/**
 * A position in the catalog's product order (creation time, then id). Clients see it only as an opaque string: the
 * base64url of {@code 1|<createdAt>|<id>}, where the leading version lets the format change without breaking cursors
 * that clients still hold.
 */
public record ProductCursor(Instant createdAt, String id) {

    static final String INVALID = "Invalid cursor";
    /** Far outside any creation time, and well inside what a Postgres timestamp can hold. */
    private static final Instant EARLIEST = Instant.parse("0001-01-01T00:00:00Z");
    private static final Instant LATEST = Instant.parse("9999-12-31T23:59:59Z");
    private static final String VERSION = "1";
    private static final String SEPARATOR = "|";

    public static ProductCursor of(Product product) {
        return new ProductCursor(product.getCreatedAt(), product.getId());
    }

    public String encode() {
        String raw = VERSION + SEPARATOR + createdAt + SEPARATOR + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /** The message never repeats the input: a cursor is client data. */
    public static ProductCursor decode(String cursor) {
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|", 3);
            if (parts.length != 3 || !VERSION.equals(parts[0]) || parts[2].isEmpty()) {
                throw invalid();
            }
            Instant createdAt = Instant.parse(parts[1]);
            if (createdAt.isBefore(EARLIEST) || createdAt.isAfter(LATEST)) {
                throw invalid();
            }
            return new ProductCursor(createdAt, parts[2]);
        } catch (IllegalArgumentException | DateTimeException e) {
            throw invalid();
        }
    }

    private static CatalogException invalid() {
        return new CatalogException(Reason.INVALID, INVALID);
    }
}
