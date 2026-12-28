package se.aurellgoods.catalog.product;

import java.util.Comparator;
import java.util.List;

/** Read models returned to GraphQL; field names match libs/contracts/graphql/catalog.graphqls. */
public final class Views {

    private Views() {
    }

    public record Money(int amount, String currency) {
    }

    /** One page of products, shaped as the contract's Relay connection. */
    public record ProductConnection(List<ProductEdge> edges, PageInfo pageInfo) {
    }

    public record ProductEdge(String cursor, ProductView node) {
    }

    public record PageInfo(boolean hasNextPage, String endCursor) {
    }

    public record CategoryView(String id, String slug, String name) {
    }

    public record ImageCredit(String creator, String license, String licenseUrl, String sourceUrl) {
    }

    public record ProductImageView(String url, String alt, ImageCredit credit) {
    }

    public record ProductAttributeView(String name, String value) {
    }

    public record ProductView(String id, String slug, String sku, String name, String description,
            List<ProductImageView> images, Money price, Money compareAtPrice, List<ProductAttributeView> attributes,
            List<CategoryView> categories, int stockAvailable, int version) {
    }

    static CategoryView of(Category category) {
        return new CategoryView(category.getId(), category.getSlug(), category.getName());
    }

    static ProductView of(Product product) {
        int sale = Pricing.salePrice(product.getListPriceAmount(), product.getDiscountPercent());
        Money price = new Money(sale, product.getCurrency());
        Money compareAt = sale < product.getListPriceAmount()
                ? new Money(product.getListPriceAmount(), product.getCurrency())
                : null;
        return new ProductView(product.getId(), product.getSlug(), product.getSku(), product.getName(),
                product.getDescription(),
                product.getImages().stream().map(Views::of).toList(),
                price, compareAt,
                product.getAttributes().stream().map(a -> new ProductAttributeView(a.getName(), a.getValue())).toList(),
                product.getCategories().stream().sorted(Comparator.comparing(Category::getName)).map(Views::of).toList(),
                product.getStockAvailable(), Math.toIntExact(product.getVersion()));
    }

    private static ProductImageView of(ProductImage image) {
        ImageCredit credit = image.hasCredit()
                ? new ImageCredit(image.getCreditCreator(), image.getCreditLicense(), image.getCreditLicenseUrl(),
                        image.getCreditSourceUrl())
                : null;
        return new ProductImageView(image.getUrl(), image.getAlt(), credit);
    }
}
