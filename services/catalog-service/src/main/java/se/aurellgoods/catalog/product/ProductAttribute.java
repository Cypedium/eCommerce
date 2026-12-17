package se.aurellgoods.catalog.product;

import jakarta.persistence.Embeddable;

@Embeddable
public class ProductAttribute {

    private String name;

    private String value;

    protected ProductAttribute() {
    }

    public ProductAttribute(String name, String value) {
        this.name = name;
        this.value = value;
    }

    public String getName() {
        return name;
    }

    public String getValue() {
        return value;
    }
}
