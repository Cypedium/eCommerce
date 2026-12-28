package se.aurellgoods.inventory.stock;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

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

    /** Increases with every change, whatever the pods' clocks say: catalog-service keeps the level with the latest one. */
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
        touch(now);
    }

    void release(int quantity, Instant now) {
        reserved -= Math.min(quantity, reserved);
        touch(now);
    }

    /** Reserved units are sold: they leave the shelf and the reservation. Available does not change. */
    void commitReserved(int quantity, Instant now) {
        int fromReserved = Math.min(quantity, reserved);
        reserved -= fromReserved;
        onHand -= quantity;
        touch(now);
    }

    /** Sells units that were not reserved (their reservation expired before the payment was captured). */
    void takeAvailable(int quantity, Instant now) {
        if (quantity > available()) {
            throw new IllegalStateException("Not enough stock for " + productId);
        }
        onHand -= quantity;
        touch(now);
    }

    void setOnHand(int onHand, Instant now) {
        if (onHand < reserved) {
            throw new StockConflictException(productId, onHand, reserved);
        }
        this.onHand = onHand;
        touch(now);
    }

    /** In microseconds, as the database stores it. The row is locked, so its last value is known. */
    private void touch(Instant now) {
        Instant time = now.truncatedTo(ChronoUnit.MICROS);
        Instant earliest = updatedAt == null ? time : updatedAt.plus(1, ChronoUnit.MICROS);
        updatedAt = time.isBefore(earliest) ? earliest : time;
    }
}
