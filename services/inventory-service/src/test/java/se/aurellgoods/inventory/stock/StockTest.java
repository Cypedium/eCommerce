package se.aurellgoods.inventory.stock;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

class StockTest {

    private static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");

    private final Stock stock = new Stock();

    @Test
    void usesTheClockInMicroseconds() {
        stock.setOnHand(5, NOW.plusNanos(1_999));

        assertThat(stock.getUpdatedAt()).isEqualTo(NOW.plusNanos(1_000));
    }

    @Test
    void timeMovesOnWithEveryChangeEvenIfTheClockDoesNot() {
        stock.setOnHand(5, NOW);

        stock.reserve(2, NOW);
        assertThat(stock.getUpdatedAt()).isEqualTo(NOW.plusNanos(1_000));

        stock.release(2, NOW.minusSeconds(60));
        assertThat(stock.getUpdatedAt()).as("another pod's clock is behind").isEqualTo(NOW.plusNanos(2_000));

        stock.takeAvailable(1, NOW.plusSeconds(1));
        assertThat(stock.getUpdatedAt()).as("the clock again").isEqualTo(NOW.plusSeconds(1));
    }
}
