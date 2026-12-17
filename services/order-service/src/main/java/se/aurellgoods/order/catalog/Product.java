package se.aurellgoods.order.catalog;

/** What order-service needs from catalog-service about one product. */
public record Product(String id, String slug, String name, Money price, int stockAvailable) {
}
