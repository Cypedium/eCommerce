package se.aurellgoods.fulfillment;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stand-ins for what fulfillment-service calls: the identity provider's token endpoint, order-service's single-order
 * endpoint and catalog-service's GraphQL API. Both services only answer fulfillment-service's own token.
 */
final class FakeServices {

    static final String SERVICE_TOKEN = "fulfillment-service-token";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    final Map<String, Map<String, Object>> orders = new ConcurrentHashMap<>();
    final Map<String, String> skus = new ConcurrentHashMap<>();
    final Map<String, AtomicInteger> orderCalls = new ConcurrentHashMap<>();
    final Map<String, AtomicInteger> orderFailures = new ConcurrentHashMap<>();
    final List<String> authorizations = new CopyOnWriteArrayList<>();
    final AtomicInteger tokenRequests = new AtomicInteger();

    private final HttpServer http;

    FakeServices() throws IOException {
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/token", this::token);
        http.createContext("/v1/admin/orders/", this::order);
        http.createContext("/graphql", this::graphql);
        http.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + http.getAddress().getPort();
    }

    /** A paid order for Anna: two mugs and a pan, shipped to Stockholm. */
    void order(String orderId, String number, String status) {
        orders.put(orderId, Map.of("id", orderId, "number", number, "customerId", "anna-sub", "status", status,
                "customerEmail", "anna@example.test",
                "lines", List.of(
                        Map.of("productId", "prod-1", "name", "Mug", "quantity", 2,
                                "unitPrice", Map.of("amount", 12900, "currency", "SEK")),
                        Map.of("productId", "prod-gone", "name", "Old lamp", "quantity", 1,
                                "unitPrice", Map.of("amount", 52400, "currency", "SEK"))),
                "shippingAddress", Map.of("fullName", "Anna Andersson", "street", "Storgatan 1", "postalCode", "111 22",
                        "city", "Stockholm", "country", "SE", "email", "anna@example.test")));
    }

    /** The next {@code times} calls for this order answer 503. */
    void failOrder(String orderId, int times) {
        orderFailures.put(orderId, new AtomicInteger(times));
    }

    int orderCalls(String orderId) {
        AtomicInteger calls = orderCalls.get(orderId);
        return calls == null ? 0 : calls.get();
    }

    void stop() {
        http.stop(0);
    }

    private void token(HttpExchange exchange) throws IOException {
        String form = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if (!form.contains("grant_type=client_credentials")) {
            respond(exchange, 400, "{\"error\":\"unsupported_grant_type\"}");
            return;
        }
        tokenRequests.incrementAndGet();
        respond(exchange, 200, "{\"access_token\":\"" + SERVICE_TOKEN + "\",\"token_type\":\"Bearer\",\"expires_in\":300}");
    }

    private void order(HttpExchange exchange) throws IOException {
        if (!authorized(exchange)) {
            return;
        }
        String orderId = exchange.getRequestURI().getPath().substring("/v1/admin/orders/".length());
        orderCalls.computeIfAbsent(orderId, id -> new AtomicInteger()).incrementAndGet();
        AtomicInteger failures = orderFailures.get(orderId);
        if (failures != null && failures.getAndDecrement() > 0) {
            respond(exchange, 503, "");
            return;
        }
        Map<String, Object> order = orders.get(orderId);
        if (order == null) {
            respond(exchange, 404, "{\"status\":404}");
            return;
        }
        respond(exchange, 200, JSON.writeValueAsString(order));
    }

    private void graphql(HttpExchange exchange) throws IOException {
        if (!authorized(exchange)) {
            return;
        }
        JsonNode request = JSON.readTree(exchange.getRequestBody());
        List<Object> found = new ArrayList<>();
        request.path("variables").path("ids").forEach(id -> {
            String sku = skus.get(id.asString());
            if (sku != null) {
                found.add(Map.of("id", id.asString(), "sku", sku));
            }
        });
        respond(exchange, 200, JSON.writeValueAsString(Map.of("data", Map.of("productsByIds", found))));
    }

    private boolean authorized(HttpExchange exchange) throws IOException {
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        authorizations.add(String.valueOf(authorization));
        if (!("Bearer " + SERVICE_TOKEN).equals(authorization)) {
            respond(exchange, 401, "");
            return false;
        }
        return true;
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
