package se.aurellgoods.order.web;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import lombok.RequiredArgsConstructor;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import se.aurellgoods.order.order.OrderQueries;
import se.aurellgoods.order.order.OrderStatus;
import se.aurellgoods.order.order.OrderView;

/** /v1/orders for shoppers (their own only, ORD-2) and /v1/admin/orders for admins (ADM-1). */
@RestController
@RequiredArgsConstructor
public class OrderController {

    private final OrderQueries orders;

    @GetMapping("/v1/orders")
    @PreAuthorize("hasRole('customer')")
    public List<OrderView> myOrders(@AuthenticationPrincipal Jwt jwt) {
        return orders.customerOrders(jwt.getSubject());
    }

    @GetMapping("/v1/orders/{orderId}")
    @PreAuthorize("hasRole('customer')")
    public OrderView myOrder(@AuthenticationPrincipal Jwt jwt, @PathVariable String orderId) {
        return found(parse(orderId).flatMap(id -> orders.customerOrder(jwt.getSubject(), id)));
    }

    @GetMapping("/v1/admin/orders")
    @PreAuthorize("hasRole('admin')")
    public List<OrderView> search(@RequestParam(required = false) OrderStatus status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return orders.search(status, from, to);
    }

    /** Also for services that act on one order, such as fulfillment-service's pick jobs (scope orders.read, ADR 0006). */
    @GetMapping("/v1/admin/orders/{orderId}")
    @PreAuthorize("hasRole('admin') or hasAuthority('SCOPE_orders.read')")
    public OrderView anyOrder(@PathVariable String orderId) {
        return found(parse(orderId).flatMap(orders::anyOrder));
    }

    /** Not a UUID: cannot exist, so 404 like any other unknown order. */
    private static Optional<UUID> parse(String orderId) {
        try {
            return Optional.of(UUID.fromString(orderId));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static OrderView found(Optional<OrderView> order) {
        return order.orElseThrow(() -> new ErrorResponseException(HttpStatus.NOT_FOUND,
                ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "Order not found."), null));
    }
}
