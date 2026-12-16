package se.aurellgoods.catalog.product;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * GraphQL {@code ProductInput}. {@code priceAmount} is the list price; a sale discount, if any, stays on the product.
 * URLs must be http(s): they end up in {@code src} and {@code href} attributes in the storefront.
 */
public record ProductInput(
        @NotBlank @Size(max = 200) @Pattern(regexp = ProductInput.SLUG) String slug,
        @NotBlank @Size(max = 64) @Pattern(regexp = ProductInput.SKU) String sku,
        @NotBlank @Size(max = 200) String name,
        @NotNull @Size(max = 4000) String description,
        @PositiveOrZero int priceAmount,
        @NotNull @Pattern(regexp = ProductInput.CURRENCY) String currency,
        @NotNull @Size(min = 1, max = 10) List<@NotBlank String> categorySlugs,
        @NotNull @Size(max = 10) List<@Valid @NotNull ImageInput> images,
        @NotNull @Size(max = 30) List<@Valid @NotNull AttributeInput> attributes) {

    static final String SLUG = "[a-z0-9]+(-[a-z0-9]+)*";
    static final String SKU = "[A-Z0-9]+(-[A-Z0-9]+)*";
    /** The MVP sells in SEK only. */
    static final String CURRENCY = "SEK";
    static final String HTTP_URL = "(?i)https?://\\S+";

    public record ImageInput(
            @NotBlank @Size(max = 2000) @Pattern(regexp = HTTP_URL) String url,
            @NotBlank @Size(max = 300) String alt,
            @Valid CreditInput credit) {
    }

    public record CreditInput(
            @NotBlank @Size(max = 300) String creator,
            @NotBlank @Size(max = 100) String license,
            @NotBlank @Size(max = 2000) @Pattern(regexp = HTTP_URL) String licenseUrl,
            @NotBlank @Size(max = 2000) @Pattern(regexp = HTTP_URL) String sourceUrl) {
    }

    public record AttributeInput(@NotBlank @Size(max = 100) String name, @NotBlank @Size(max = 300) String value) {
    }
}
