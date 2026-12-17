package se.aurellgoods.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import se.aurellgoods.catalog.product.Pricing;

/** Same cases as applyDiscount in frontend/packages/shared: whole kronor, half-up. */
class PricingTest {

    @ParameterizedTest
    @CsvSource(nullValues = "null", value = {
            "69900, 25, 52400",   // 524.25 kr -> 524 kr
            "219000, 20, 175200",
            "14900, 5, 14200",    // 141.55 kr -> 142 kr
            "10000, 15, 8500",
            "9900, 50, 5000",     // 49.50 kr -> 50 kr (half-up)
            "24900, null, 24900",
            "24900, 0, 24900",
            "0, 25, 0"
    })
    void salePriceRoundsToWholeKronor(int list, Integer percent, int expected) {
        assertThat(Pricing.salePrice(list, percent)).isEqualTo(expected);
    }
}
