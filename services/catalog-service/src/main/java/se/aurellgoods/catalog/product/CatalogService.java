package se.aurellgoods.catalog.product;

import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import se.aurellgoods.catalog.product.CatalogException.Reason;
import se.aurellgoods.catalog.product.Views.CategoryView;
import se.aurellgoods.catalog.product.Views.ProductView;

@Service
@Transactional(readOnly = true)
public class CatalogService {

    public static final int DEFAULT_PAGE_SIZE = 50;
    /** The whole MVP catalog (130 products) fits in one page; the storefront asks for 200. */
    public static final int MAX_PAGE_SIZE = 200;
    public static final int MAX_IDS = 200;

    private final ProductRepository products;
    private final CategoryRepository categories;
    private final Clock clock;

    public CatalogService(ProductRepository products, CategoryRepository categories, Clock clock) {
        this.products = products;
        this.categories = categories;
        this.clock = clock;
    }

    public List<ProductView> products(String categorySlug, Integer first) {
        int size = Math.clamp(first == null ? DEFAULT_PAGE_SIZE : first, 0, MAX_PAGE_SIZE);
        if (size == 0) {
            return List.of();
        }
        List<Product> page = categorySlug == null || categorySlug.isBlank()
                ? products.findPage(Limit.of(size))
                : products.findPageByCategory(categorySlug, Limit.of(size));
        return page.stream().map(Views::of).toList();
    }

    public Optional<ProductView> productBySlug(String slug) {
        return products.findBySlug(slug).map(Views::of);
    }

    /** In the order requested; unknown IDs are left out. */
    public List<ProductView> productsByIds(List<String> ids) {
        if (ids.size() > MAX_IDS) {
            throw new CatalogException(Reason.INVALID, "At most " + MAX_IDS + " ids per request");
        }
        Map<String, Product> found = products.findAllById(new LinkedHashSet<>(ids)).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity()));
        return ids.stream().distinct().map(found::get).filter(p -> p != null).map(Views::of).toList();
    }

    public List<CategoryView> categories() {
        return categories.findAllByOrderByNameAsc().stream().map(Views::of).toList();
    }

    @Transactional
    public ProductView createProduct(ProductInput input) {
        if (products.existsBySlug(input.slug())) {
            throw new CatalogException(Reason.INVALID, "A product with this slug already exists");
        }
        if (products.existsBySku(input.sku())) {
            throw new CatalogException(Reason.INVALID, "A product with this SKU already exists");
        }
        Instant now = clock.instant();
        Product product = new Product("prod-" + products.nextProductNumber(), now);
        apply(product, input, now);
        return Views.of(products.save(product));
    }

    @Transactional
    public ProductView updateProduct(String id, ProductInput input) {
        Product product = products.findById(id)
                .orElseThrow(() -> new CatalogException(Reason.NOT_FOUND, "Product not found"));
        if (products.existsBySlugAndIdNot(input.slug(), id)) {
            throw new CatalogException(Reason.INVALID, "A product with this slug already exists");
        }
        if (products.existsBySkuAndIdNot(input.sku(), id)) {
            throw new CatalogException(Reason.INVALID, "A product with this SKU already exists");
        }
        apply(product, input, clock.instant());
        return Views.of(products.saveAndFlush(product));
    }

    /** Returns {@code true} if the stock level was applied, {@code false} if the product is unknown or a newer level is stored. */
    @Transactional
    public boolean applyStockChange(String productId, int available, Instant occurredAt) {
        return products.updateStock(productId, available, occurredAt) == 1;
    }

    private void apply(Product product, ProductInput input, Instant now) {
        Set<String> wanted = new HashSet<>(input.categorySlugs());
        List<Category> resolved = categories.findBySlugIn(wanted);
        if (resolved.size() != wanted.size()) {
            throw new CatalogException(Reason.INVALID, "Unknown category in categorySlugs");
        }
        product.update(input.slug(), input.sku(), input.name(), input.description(), input.priceAmount(),
                input.currency(), resolved,
                input.images().stream().map(CatalogService::image).toList(),
                input.attributes().stream().map(a -> new ProductAttribute(a.name(), a.value())).toList(),
                now);
    }

    private static ProductImage image(ProductInput.ImageInput input) {
        ProductInput.CreditInput credit = input.credit();
        return credit == null
                ? new ProductImage(input.url(), input.alt(), null, null, null, null)
                : new ProductImage(input.url(), input.alt(), credit.creator(), credit.license(), credit.licenseUrl(),
                        credit.sourceUrl());
    }
}
