package se.aurellgoods.notification;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stand-ins for the identity provider's token endpoint and order-service's single-order endpoint, which only answers
 * notification-service's own token.
 */
final class FakeServices {

    private static final String SERVICE_TOKEN = "notification-service-token";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Map<String, Map<String, Object>> orders = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> calls = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> failures = new ConcurrentHashMap<>();
    private final HttpServer http;

    FakeServices() throws IOException {
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/token", exchange ->
                respond(exchange, 200, "{\"access_token\":\"" + SERVICE_TOKEN + "\",\"token_type\":\"Bearer\",\"expires_in\":300}"));
        http.createContext("/v1/admin/orders/", this::order);
        http.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + http.getAddress().getPort();
    }

    /** Two mugs and a pan for {@code name}, whose account email differs from the one typed at checkout. */
    void order(String orderId, String number, String status, String name, String email, String product) {
        orders.put(orderId, Map.of("id", orderId, "number", number, "customerId", "anna-sub", "status", status,
                "customerEmail", email,
                "lines", List.of(
                        Map.of("productId", "prod-1", "name", product, "quantity", 2,
                                "unitPrice", Map.of("amount", 12950, "currency", "SEK")),
                        Map.of("productId", "prod-2", "name", "Pan", "quantity", 1,
                                "unitPrice", Map.of("amount", 109900, "currency", "SEK"))),
                "total", Map.of("amount", 135800, "currency", "SEK"),
                "shippingAddress", Map.of("fullName", name, "street", "Storgatan 1", "postalCode", "111 22",
                        "city", "Stockholm", "country", "SE", "email", "typed-at-checkout@example.test")));
    }

    /** The next {@code times} calls for this order answer 503. */
    void failOrder(String orderId, int times) {
        failures.put(orderId, new AtomicInteger(times));
    }

    int orderCalls(String orderId) {
        AtomicInteger count = calls.get(orderId);
        return count == null ? 0 : count.get();
    }

    void stop() {
        http.stop(0);
    }

    private void order(HttpExchange exchange) throws IOException {
        if (!("Bearer " + SERVICE_TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            respond(exchange, 401, "");
            return;
        }
        String orderId = exchange.getRequestURI().getPath().substring("/v1/admin/orders/".length());
        calls.computeIfAbsent(orderId, id -> new AtomicInteger()).incrementAndGet();
        AtomicInteger left = failures.get(orderId);
        if (left != null && left.getAndDecrement() > 0) {
            respond(exchange, 503, "");
            return;
        }
        Map<String, Object> order = orders.get(orderId);
        respond(exchange, order == null ? 404 : 200, order == null ? "{\"status\":404}" : JSON.writeValueAsString(order));
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
