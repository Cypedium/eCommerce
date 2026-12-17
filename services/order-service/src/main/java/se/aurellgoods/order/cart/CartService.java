package se.aurellgoods.order.cart;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.web.ErrorResponseException;

import se.aurellgoods.order.OrderProperties;
import se.aurellgoods.order.catalog.CatalogClient;
import se.aurellgoods.order.catalog.Money;
import se.aurellgoods.order.catalog.Product;

/** The shopper's cart (libs/contracts/openapi/order-service.v1.yaml, /cart). Names and prices come from the catalog. */
@Service
@RequiredArgsConstructor
public class CartService {

    public static final int MAX_QUANTITY = 99;

    private final CartStore store;
    private final CatalogClient catalog;
    private final OrderProperties properties;

    public record CartLine(String productId, String slug, String name, int quantity, Money unitPrice, Money lineTotal,
            int stockAvailable) {
    }

    public record Cart(List<CartLine> lines, Money total, int itemCount) {
    }

    public Cart view(String customerId) {
        return view(store.lines(customerId));
    }

    public Cart add(String customerId, String productId, int quantity) {
        if (!catalog.productsByIds(List.of(productId)).containsKey(productId)) {
            throw problem(HttpStatus.NOT_FOUND, "Product " + productId + " is not in the catalog.");
        }
        if (!store.contains(customerId, productId) && store.lineCount(customerId) >= properties.maxCartLines()) {
            throw problem(HttpStatus.BAD_REQUEST, "A cart holds at most " + properties.maxCartLines() + " products.");
        }
        if (store.add(customerId, productId, quantity, MAX_QUANTITY) > MAX_QUANTITY) {
            throw problem(HttpStatus.BAD_REQUEST, "At most " + MAX_QUANTITY + " of one product per order.");
        }
        return view(customerId);
    }

    public Cart setQuantity(String customerId, String productId, int quantity) {
        if (!store.contains(customerId, productId)) {
            throw problem(HttpStatus.NOT_FOUND, "Product " + productId + " is not in the cart.");
        }
        store.set(customerId, productId, quantity);
        return view(customerId);
    }

    public Cart remove(String customerId, String productId) {
        store.remove(customerId, productId);
        return view(customerId);
    }

    /** Lines whose product left the catalog are not shown and cannot be bought. */
    Cart view(List<CartStore.Line> lines) {
        Map<String, Product> products = catalog.productsByIds(lines.stream().map(CartStore.Line::productId).toList());
        List<CartLine> shown = lines.stream()
                .filter(line -> products.containsKey(line.productId()))
                .map(line -> {
                    Product product = products.get(line.productId());
                    return new CartLine(product.id(), product.slug(), product.name(), line.quantity(), product.price(),
                            product.price().times(line.quantity()), product.stockAvailable());
                })
                .toList();
        long total = shown.stream().mapToLong(line -> line.lineTotal().amount()).sum();
        int items = shown.stream().mapToInt(CartLine::quantity).sum();
        return new Cart(shown, Money.sek(total), items);
    }

    static ErrorResponseException problem(HttpStatus status, String detail) {
        return new ErrorResponseException(status, ProblemDetail.forStatusAndDetail(status, detail), null);
    }
}
