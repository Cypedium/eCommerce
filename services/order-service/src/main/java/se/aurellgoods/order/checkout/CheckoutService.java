package se.aurellgoods.order.checkout;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.util.UriComponentsBuilder;

import se.aurellgoods.order.OrderProperties;
import se.aurellgoods.order.cart.CartStore;
import se.aurellgoods.order.catalog.CatalogClient;
import se.aurellgoods.order.catalog.Product;
import se.aurellgoods.order.order.OrderLine;
import se.aurellgoods.order.order.OrderQueries;
import se.aurellgoods.order.order.OrderView;
import se.aurellgoods.order.order.ShippingAddress;

/**
 * POST /v1/checkout (ORD-1): the cart becomes an order with its stock reserved, or nothing happens.
 *
 * <p>The order ID is derived from the shopper and the Idempotency-Key, so a retried request finds the order it
 * created, and inventory-service (idempotent by order ID) returns its first answer too (ADR 0004). If there is no
 * order yet and the first attempt's reservation has ended or holds another cart, the shopper gets a 409.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CheckoutService {

    private final CartStore cart;
    private final CatalogClient catalog;
    private final InventoryClient inventory;
    private final OrderWriter writer;
    private final OrderQueries queries;
    private final OrderProperties properties;

    public OrderView checkout(String customerId, String tokenEmail, UUID idempotencyKey, CheckoutRequest request) {
        UUID orderId = orderId(customerId, idempotencyKey);
        Optional<OrderView> existing = queries.customerOrder(customerId, orderId);
        if (existing.isPresent()) {
            clearCartIfStillOrdered(customerId, existing.get());
            return existing.get();
        }
        String returnUrl = returnUrl(request.returnUrl(), orderId);

        List<CartStore.Line> lines = cart.lines(customerId);
        if (lines.isEmpty()) {
            throw problem(HttpStatus.BAD_REQUEST, "The cart is empty.");
        }
        Map<String, Product> products = catalog.productsByIds(lines.stream().map(CartStore.Line::productId).toList());
        List<String> unavailable = lines.stream().map(CartStore.Line::productId)
                .filter(id -> !products.containsKey(id)).toList();
        if (!unavailable.isEmpty()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                    "Some products are no longer sold. Remove them from the cart.");
            problem.setProperty("unavailable", unavailable);
            throw new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
        }
        Set<String> currencies = products.values().stream().map(p -> p.price().currency()).collect(Collectors.toSet());
        if (currencies.size() != 1) {
            throw problem(HttpStatus.CONFLICT, "The cart mixes currencies.");
        }

        SortedMap<String, Integer> quantities = new TreeMap<>();
        lines.forEach(line -> quantities.merge(line.productId(), line.quantity(), Integer::sum));
        InventoryClient.Reservation reservation;
        try {
            reservation = inventory.reserve(orderId, quantities);
        } catch (ReservationConflictException e) {
            // Unless the same request, sent twice at once, created the order in the meantime.
            log.info("Checkout {} cannot reuse its earlier reservation", orderId);
            return queries.customerOrder(customerId, orderId).orElseThrow(() -> problem(HttpStatus.CONFLICT,
                    "Your cart has changed or your items are no longer held. Check your cart and place the order again."));
        }
        if (!reservation.reserved()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                    "Not enough stock for one or more products.");
            problem.setProperty("shortages", reservation.shortages());
            throw new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
        }

        List<OrderLine> orderLines = lines.stream().map(line -> {
            Product product = products.get(line.productId());
            return new OrderLine(product.id(), product.name(), line.quantity(), product.price().amount());
        }).toList();
        OrderView order;
        try {
            order = writer.create(orderId, customerId, email(tokenEmail, request), orderLines,
                    currencies.iterator().next(), address(request.shippingAddress()), returnUrl);
        } catch (DataIntegrityViolationException e) {
            // The same request, sent twice at once: the other one created the order.
            order = queries.customerOrder(customerId, orderId).orElseThrow(() -> e);
        }
        try {
            cart.clear(customerId);
        } catch (RuntimeException e) {
            log.warn("Order {} placed but its cart was not cleared: {}", orderId, e.getClass().getSimpleName());
        }
        return order;
    }

    /**
     * For a retry whose first attempt created the order but did not get to empty the cart. A cart with anything else in
     * it is kept: the shopper has changed it since.
     */
    private void clearCartIfStillOrdered(String customerId, OrderView order) {
        try {
            Map<String, Integer> ordered = order.lines().stream()
                    .collect(Collectors.toMap(OrderView.Line::productId, OrderView.Line::quantity, Integer::sum));
            Map<String, Integer> inCart = cart.lines(customerId).stream()
                    .collect(Collectors.toMap(CartStore.Line::productId, CartStore.Line::quantity, Integer::sum));
            if (inCart.equals(ordered)) {
                cart.clear(customerId);
            }
        } catch (RuntimeException e) {
            log.warn("The cart of order {} was not checked on a retry: {}", order.id(), e.getClass().getSimpleName());
        }
    }

    /** Same shopper and key, same order: a name-based UUID, so nothing extra to store. */
    static UUID orderId(String customerId, UUID idempotencyKey) {
        return UUID.nameUUIDFromBytes((customerId + "\n" + idempotencyKey).getBytes(StandardCharsets.UTF_8));
    }

    /** Only the storefront's own origins, so the payment page cannot become an open redirect. */
    String returnUrl(String requested, UUID orderId) {
        URI uri;
        try {
            uri = new URI(requested);
        } catch (URISyntaxException e) {
            throw problem(HttpStatus.BAD_REQUEST, "returnUrl is not a valid URL.");
        }
        boolean allowed = uri.getRawUserInfo() == null && uri.getRawFragment() == null
                && properties.returnUrlOrigins().stream().anyMatch(origin -> sameOrigin(origin, uri));
        if (!allowed) {
            throw problem(HttpStatus.BAD_REQUEST, "returnUrl must point to the storefront.");
        }
        return UriComponentsBuilder.fromUri(uri).replaceQueryParam("orderId", orderId).build().toUriString();
    }

    private static boolean sameOrigin(URI origin, URI uri) {
        return origin.getScheme().equalsIgnoreCase(String.valueOf(uri.getScheme()))
                && origin.getHost().equalsIgnoreCase(String.valueOf(uri.getHost()))
                && port(origin) == port(uri);
    }

    private static int port(URI uri) {
        return uri.getPort() != -1 ? uri.getPort() : "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static String email(String tokenEmail, CheckoutRequest request) {
        return tokenEmail == null || tokenEmail.isBlank() ? request.shippingAddress().email() : tokenEmail;
    }

    private static ShippingAddress address(CheckoutRequest.Address address) {
        String phone = address.phone() == null || address.phone().isBlank() ? null : address.phone().trim();
        return new ShippingAddress(address.fullName().trim(), address.street().trim(), address.postalCode(),
                address.city().trim(), address.country(), address.email().trim(), phone);
    }

    private static ErrorResponseException problem(HttpStatus status, String detail) {
        return new ErrorResponseException(status, ProblemDetail.forStatusAndDetail(status, detail), null);
    }
}
