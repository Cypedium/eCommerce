package se.aurellgoods.inventory.stock;

import lombok.Getter;

/** An admin's edit was based on an on-hand value that is no longer the current one. */
@Getter
public class StockChangedException extends RuntimeException {

    private final int expected;
    private final int actual;

    public StockChangedException(String productId, int expected, int actual) {
        super("onHand of " + productId + " is " + actual + ", not " + expected);
        this.expected = expected;
        this.actual = actual;
    }
}
