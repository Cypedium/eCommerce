package se.aurellgoods.payment.payment;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** A line of order.placed; Klarna shows them to the shopper. */
@Embeddable
@Getter
@AllArgsConstructor
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PaymentLine {

    @Column(name = "product_id")
    private String productId;

    private String name;

    private int quantity;

    @Column(name = "unit_amount")
    private long unitAmount;

    public long total() {
        return Math.multiplyExact(unitAmount, quantity);
    }
}
