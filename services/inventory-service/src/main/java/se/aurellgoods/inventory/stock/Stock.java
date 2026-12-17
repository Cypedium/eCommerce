package se.aurellgoods.inventory.stock;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** Units of one product: on hand in the warehouse, and how many of them are held by active reservations. */
@Entity
@Table(name = "stock")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Stock {

    @Id
    @Column(name = "product_id")
    private String productId;

    @Column(name = "on_hand")
    private int onHand;

    private int reserved;

    @Column(name = "updated_at")
    private Instant updatedAt;

    /** Units that can still be reserved. */
    public int available() {
        return onHand - reserved;
    }

    void reserve(int quantity, Instant now) {
        if (quantity > available()) {
            throw new IllegalStateException("Not enough stock for " + productId);
        }
        reserved += quantity;
        updatedAt = now;
    }

    void release(int quantity, Instant now) {
        reserved -= Math.min(quantity, reserved);
        updatedAt = now;
    }

    /** Reserved units are sold: they leave the shelf and the reservation. Available does not change. */
    void commitReserved(int quantity, Instant now) {
        int fromReserved = Math.min(quantity, reserved);
        reserved -= fromReserved;
        onHand -= quantity;
        updatedAt = now;
    }

    /** Sells units that were not reserved (their reservation expired before the payment was captured). */
    void takeAvailable(int quantity, Instant now) {
        if (quantity > available()) {
            throw new IllegalStateException("Not enough stock for " + productId);
        }
        onHand -= quantity;
        updatedAt = now;
    }

    void setOnHand(int onHand, Instant now) {
        if (onHand < reserved) {
            throw new StockConflictException(productId, onHand, reserved);
        }
        this.onHand = onHand;
        updatedAt = now;
    }
}
