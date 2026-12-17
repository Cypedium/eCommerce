package se.aurellgoods.catalog.product;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

@Entity
@Table(name = "product")
public class Product {

    @Id
    private String id;

    private String slug;

    private String sku;

    private String name;

    private String description;

    @Column(name = "list_price_amount")
    private int listPriceAmount;

    private String currency;

    @Column(name = "discount_percent")
    private Integer discountPercent;

    /** Owned by the stock-changed consumer: written with a guarded update, never by admin edits. */
    @Column(name = "stock_available", updatable = false)
    private int stockAvailable;

    @Column(name = "stock_updated_at", updatable = false)
    private Instant stockUpdatedAt;

    @Column(name = "created_at", updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @Version
    private long version;

    @ManyToMany
    @JoinTable(name = "product_category",
            joinColumns = @JoinColumn(name = "product_id"),
            inverseJoinColumns = @JoinColumn(name = "category_id"))
    private Set<Category> categories = new LinkedHashSet<>();

    @ElementCollection
    @CollectionTable(name = "product_image", joinColumns = @JoinColumn(name = "product_id"))
    @OrderColumn(name = "position")
    private List<ProductImage> images = new ArrayList<>();

    @ElementCollection
    @CollectionTable(name = "product_attribute", joinColumns = @JoinColumn(name = "product_id"))
    @OrderColumn(name = "position")
    private List<ProductAttribute> attributes = new ArrayList<>();

    protected Product() {
    }

    /** A new product: no sale discount, no stock until inventory-service reports some. */
    public Product(String id, Instant now) {
        this.id = id;
        this.createdAt = now;
        this.updatedAt = now;
    }

    /** Replaces everything an admin can edit. The sale discount and stock are left as they are. */
    public void update(String slug, String sku, String name, String description, int listPriceAmount, String currency,
            Collection<Category> categories, List<ProductImage> images, List<ProductAttribute> attributes, Instant now) {
        this.slug = slug;
        this.sku = sku;
        this.name = name;
        this.description = description;
        this.listPriceAmount = listPriceAmount;
        this.currency = currency;
        this.categories.clear();
        this.categories.addAll(categories);
        this.images.clear();
        this.images.addAll(images);
        this.attributes.clear();
        this.attributes.addAll(attributes);
        this.updatedAt = now;
    }

    public String getId() {
        return id;
    }

    public String getSlug() {
        return slug;
    }

    public String getSku() {
        return sku;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public int getListPriceAmount() {
        return listPriceAmount;
    }

    public String getCurrency() {
        return currency;
    }

    public Integer getDiscountPercent() {
        return discountPercent;
    }

    public int getStockAvailable() {
        return stockAvailable;
    }

    public Set<Category> getCategories() {
        return categories;
    }

    public List<ProductImage> getImages() {
        return images;
    }

    public List<ProductAttribute> getAttributes() {
        return attributes;
    }
}
