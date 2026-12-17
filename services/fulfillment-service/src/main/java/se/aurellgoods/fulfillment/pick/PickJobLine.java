package se.aurellgoods.fulfillment.pick;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Embeddable
@Getter
@AllArgsConstructor
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PickJobLine {

    @Column(name = "product_id")
    private String productId;

    private String sku;

    private String name;

    private int quantity;
}
