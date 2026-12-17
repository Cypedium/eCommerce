package se.aurellgoods.order.web;

import java.util.UUID;

import jakarta.validation.Valid;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import se.aurellgoods.order.checkout.CheckoutRequest;
import se.aurellgoods.order.checkout.CheckoutService;
import se.aurellgoods.order.order.OrderView;

/** POST /v1/checkout (ORD-1). A repeated Idempotency-Key returns the original order, again with 201. */
@RestController
@RequiredArgsConstructor
public class CheckoutController {

    private final CheckoutService checkout;

    /** nextAction stays empty until payment-service hands out the provider's payment page. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CheckoutResult(OrderView order, NextAction nextAction) {
    }

    public record NextAction(String type, String url) {
    }

    @PostMapping("/v1/checkout")
    @PreAuthorize("hasRole('customer')")
    @ResponseStatus(HttpStatus.CREATED)
    public CheckoutResult checkout(@AuthenticationPrincipal Jwt jwt, @RequestHeader("Idempotency-Key") UUID idempotencyKey,
            @Valid @RequestBody CheckoutRequest body) {
        return new CheckoutResult(checkout.checkout(jwt.getSubject(), jwt.getClaimAsString("email"), idempotencyKey, body),
                null);
    }
}
