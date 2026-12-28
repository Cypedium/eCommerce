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

import lombok.RequiredArgsConstructor;

import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import se.aurellgoods.catalog.product.CatalogException.Reason;
import se.aurellgoods.catalog.product.Views.CategoryView;
import se.aurellgoods.catalog.product.Views.PageInfo;
import se.aurellgoods.catalog.product.Views.ProductConnection;
import se.aurellgoods.catalog.product.Views.ProductEdge;
import se.aurellgoods.catalog.product.Views.ProductView;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CatalogService {

    public static final int DEFAULT_PAGE_SIZE = 50;
    /** The whole MVP catalog (130 products) fits in one page; the storefront asks for 200. */
    public static final int MAX_PAGE_SIZE = 200;
    public static final int MAX_IDS = 200;

    private final ProductRepository products;
    private final CategoryRepository categories;
    private final Clock clock;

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

    /**
     * One page of products after {@code after} (from the start when null). Reads one product more than asked for, to
     * tell whether another page follows without a count query.
     */
    public ProductConnection productPage(String categorySlug, Integer first, String after) {
        int size = first == null ? DEFAULT_PAGE_SIZE : first;
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new CatalogException(Reason.INVALID, "first must be from 1 to " + MAX_PAGE_SIZE);
        }
        boolean allCategories = categorySlug == null || categorySlug.isBlank();
        List<Product> rows;
        if (after == null) {
            rows = allCategories
                    ? products.findPage(Limit.of(size + 1))
                    : products.findPageByCategory(categorySlug, Limit.of(size + 1));
        } else {
            ProductCursor cursor = ProductCursor.decode(after);
            rows = allCategories
                    ? products.findPageAfter(cursor.createdAt(), cursor.id(), size + 1)
                    : products.findPageByCategoryAfter(categorySlug, cursor.createdAt(), cursor.id(), size + 1);
        }
        List<ProductEdge> edges = rows.stream().limit(size)
                .map(product -> new ProductEdge(ProductCursor.of(product).encode(), Views.of(product)))
                .toList();
        String endCursor = edges.isEmpty() ? null : edges.getLast().cursor();
        return new ProductConnection(edges, new PageInfo(rows.size() > size, endCursor));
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
        // Flushed first: writing the lists raises the version, and the answer must carry the stored one.
        return Views.of(products.saveAndFlush(product));
    }

    /** With an expected version (nullable), refused if the product was edited since the admin loaded it. */
    @Transactional
    public ProductView updateProduct(String id, ProductInput input, Integer expectedVersion) {
        Product product = products.findById(id)
                .orElseThrow(() -> new CatalogException(Reason.NOT_FOUND, "Product not found"));
        if (expectedVersion != null && expectedVersion != product.getVersion()) {
            throw new CatalogException(Reason.INVALID, CatalogException.EDITED_MEANWHILE);
        }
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
