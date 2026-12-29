package se.aurellgoods.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import se.aurellgoods.catalog.product.CatalogException;
import se.aurellgoods.catalog.product.ProductCursor;

class ProductCursorTest {

    private static String encoded(String raw) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void roundTripsCreationTimeAndId() {
        ProductCursor cursor = new ProductCursor(Instant.parse("2026-12-18T10:15:30.123456Z"), "prod-1001");

        String text = cursor.encode();

        assertThat(text).as("URL-safe, no padding").matches("[A-Za-z0-9_-]+");
        assertThat(ProductCursor.decode(text)).isEqualTo(cursor);
    }

    @Test
    void keepsAnIdThatContainsTheSeparator() {
        ProductCursor cursor = new ProductCursor(Instant.parse("2026-01-01T00:00:00Z"), "odd|id");

        assertThat(ProductCursor.decode(cursor.encode())).isEqualTo(cursor);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not base64 !", "bm9wZQ"})
    void rejectsTextThatIsNotACursor(String text) {
        assertThatThrownBy(() -> ProductCursor.decode(text))
                .isInstanceOf(CatalogException.class).hasMessage("Invalid cursor");
    }

    @Test
    void rejectsATimeTheDatabaseCannotHold() {
        for (Instant time : new Instant[] {Instant.MIN, Instant.MAX}) {
            assertThatThrownBy(() -> ProductCursor.decode(encoded("1|" + time + "|prod-1")))
                    .isInstanceOf(CatalogException.class).hasMessage("Invalid cursor");
        }
    }

    @Test
    void rejectsAnotherVersionABadTimeOrAMissingId() {
        for (String raw : new String[] {"2|2026-01-01T00:00:00Z|prod-1", "1|yesterday|prod-1", "1|2026-01-01T00:00:00Z|"}) {
            assertThatThrownBy(() -> ProductCursor.decode(encoded(raw)))
                    .as(raw).isInstanceOf(CatalogException.class).hasMessage("Invalid cursor");
        }
    }
}
