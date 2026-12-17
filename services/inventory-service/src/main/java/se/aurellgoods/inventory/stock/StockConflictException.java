package se.aurellgoods.inventory.stock;

import lombok.Getter;

/** An admin tried to set on-hand below the units already reserved. */
@Getter
public class StockConflictException extends RuntimeException {

    private final int reserved;

    public StockConflictException(String productId, int requestedOnHand, int reserved) {
        super("onHand " + requestedOnHand + " would drop below the " + reserved + " reserved units of " + productId);
        this.reserved = reserved;
    }
}
