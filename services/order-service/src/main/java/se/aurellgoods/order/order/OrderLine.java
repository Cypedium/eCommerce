package se.aurellgoods.order.order;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** A bought product, with the name and price the shopper saw at checkout. */
@Embeddable
@Getter
@AllArgsConstructor
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OrderLine {

    @Column(name = "product_id")
    private String productId;

    private String name;

    private int quantity;

    @Column(name = "unit_amount")
    private long unitAmount;
}
