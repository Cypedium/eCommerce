package se.aurellgoods.order.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import lombok.RequiredArgsConstructor;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import se.aurellgoods.order.cart.CartService;
import se.aurellgoods.order.cart.CartService.Cart;

/** /v1/cart in libs/contracts/openapi/order-service.v1.yaml. The cart belongs to the token's subject. */
@RestController
@RequestMapping("/v1/cart")
@PreAuthorize("hasRole('customer')")
@RequiredArgsConstructor
public class CartController {

    static final String PRODUCT_ID = "[A-Za-z0-9][A-Za-z0-9_-]{0,63}";

    private final CartService carts;

    public record AddItem(@NotNull @Pattern(regexp = PRODUCT_ID) String productId,
            @NotNull @Min(1) @Max(CartService.MAX_QUANTITY) Integer quantity) {
    }

    public record SetQuantity(@NotNull @Min(1) @Max(CartService.MAX_QUANTITY) Integer quantity) {
    }

    @GetMapping
    public Cart cart(@AuthenticationPrincipal Jwt jwt) {
        return carts.view(jwt.getSubject());
    }

    @PostMapping("/items")
    public Cart add(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody AddItem body) {
        return carts.add(jwt.getSubject(), body.productId(), body.quantity());
    }

    @PatchMapping("/items/{productId}")
    public Cart setQuantity(@AuthenticationPrincipal Jwt jwt, @PathVariable @Pattern(regexp = PRODUCT_ID) String productId,
            @Valid @RequestBody SetQuantity body) {
        return carts.setQuantity(jwt.getSubject(), productId, body.quantity());
    }

    @DeleteMapping("/items/{productId}")
    public Cart remove(@AuthenticationPrincipal Jwt jwt, @PathVariable @Pattern(regexp = PRODUCT_ID) String productId) {
        return carts.remove(jwt.getSubject(), productId);
    }
}
