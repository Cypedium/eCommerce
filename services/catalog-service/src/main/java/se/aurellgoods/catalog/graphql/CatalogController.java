package se.aurellgoods.catalog.graphql;

import java.util.List;

import jakarta.validation.Valid;

import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;

import se.aurellgoods.catalog.product.CatalogService;
import se.aurellgoods.catalog.product.ProductInput;
import se.aurellgoods.catalog.product.Views.CategoryView;
import se.aurellgoods.catalog.product.Views.ProductView;

/** libs/contracts/graphql/catalog.graphqls. Any valid token may read; mutations need the admin role. */
@Controller
public class CatalogController {

    private final CatalogService catalog;

    public CatalogController(CatalogService catalog) {
        this.catalog = catalog;
    }

    @QueryMapping
    public List<ProductView> products(@Argument String categorySlug, @Argument Integer first) {
        return catalog.products(categorySlug, first);
    }

    @QueryMapping
    public ProductView product(@Argument String slug) {
        return catalog.productBySlug(slug).orElse(null);
    }

    @QueryMapping
    public List<ProductView> productsByIds(@Argument List<String> ids) {
        return catalog.productsByIds(ids);
    }

    @QueryMapping
    public List<CategoryView> categories() {
        return catalog.categories();
    }

    @MutationMapping
    @PreAuthorize("hasRole('admin')")
    public ProductView createProduct(@Argument @Valid ProductInput input) {
        return catalog.createProduct(input);
    }

    @MutationMapping
    @PreAuthorize("hasRole('admin')")
    public ProductView updateProduct(@Argument String id, @Argument @Valid ProductInput input) {
        return catalog.updateProduct(id, input);
    }
}
