package se.aurellgoods.order.web;

import java.time.LocalDate;
import java.util.List;

import lombok.RequiredArgsConstructor;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import se.aurellgoods.order.order.OrderQueries;
import se.aurellgoods.order.order.OrderStatus;
import se.aurellgoods.order.order.OrderView;
import se.aurellgoods.platform.web.NotFoundException;
import se.aurellgoods.platform.web.ResourceIds;

/** /v1/orders for shoppers (their own only, ORD-2) and /v1/admin/orders for admins (ADM-1). */
@RestController
@RequiredArgsConstructor
public class OrderController {

    private static final String ORDER = "Order";

    private final OrderQueries orders;

    @GetMapping("/v1/orders")
    @PreAuthorize("hasRole('customer')")
    public List<OrderView> myOrders(@AuthenticationPrincipal Jwt jwt) {
        return orders.customerOrders(jwt.getSubject());
    }

    @GetMapping("/v1/orders/{orderId}")
    @PreAuthorize("hasRole('customer')")
    public OrderView myOrder(@AuthenticationPrincipal Jwt jwt, @PathVariable String orderId) {
        return orders.customerOrder(jwt.getSubject(), ResourceIds.uuid(orderId, ORDER))
                .orElseThrow(() -> new NotFoundException(ORDER));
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
        return orders.anyOrder(ResourceIds.uuid(orderId, ORDER)).orElseThrow(() -> new NotFoundException(ORDER));
    }
}
