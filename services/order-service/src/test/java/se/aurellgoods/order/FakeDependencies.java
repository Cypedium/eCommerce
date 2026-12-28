package se.aurellgoods.order;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.grpc.Grpc;
import io.grpc.InsecureServerCredentials;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import se.aurellgoods.contracts.inventory.v1.InventoryServiceGrpc;
import se.aurellgoods.contracts.inventory.v1.ReleaseStockRequest;
import se.aurellgoods.contracts.inventory.v1.ReleaseStockResponse;
import se.aurellgoods.contracts.inventory.v1.ReserveStockRequest;
import se.aurellgoods.contracts.inventory.v1.ReserveStockResponse;
import se.aurellgoods.contracts.inventory.v1.Shortage;
import se.aurellgoods.contracts.inventory.v1.StockLine;

/**
 * Stand-ins for what order-service calls: the identity provider's token endpoint, catalog-service's GraphQL API and
 * inventory-service's gRPC API. Each one only answers order-service's own service token.
 */
final class FakeDependencies {

    static final String SERVICE_TOKEN = "order-service-token";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    final AtomicBoolean loginServerDown = new AtomicBoolean();
    final AtomicInteger tokenRequests = new AtomicInteger();
    final Map<String, Map<String, Object>> products = new ConcurrentHashMap<>();
    final AtomicBoolean catalogDown = new AtomicBoolean();
    final List<String> catalogAuthorizations = new CopyOnWriteArrayList<>();

    final Map<String, Integer> stock = new ConcurrentHashMap<>();
    final Map<String, ReserveStockResponse> reservations = new ConcurrentHashMap<>();
    final List<ReserveStockRequest> reserveCalls = new CopyOnWriteArrayList<>();
    final List<String> releasedOrders = new CopyOnWriteArrayList<>();
    final List<String> grpcAuthorizations = new CopyOnWriteArrayList<>();
    final AtomicBoolean inventoryDown = new AtomicBoolean();
    /** The next reservation is made, but order-service never hears of it. */
    final AtomicBoolean loseNextAnswer = new AtomicBoolean();
    final Set<String> expiredOrders = ConcurrentHashMap.newKeySet();
    /** Runs once, when the next ReserveStock call arrives and before it is handled. */
    final AtomicReference<Runnable> beforeNextReserve = new AtomicReference<>();
    private final Map<String, List<StockLine>> reservedLines = new ConcurrentHashMap<>();

    private final HttpServer http;
    private final Server grpc;

    FakeDependencies() throws IOException {
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/token", this::token);
        http.createContext("/graphql", this::graphql);
        http.start();
        grpc = Grpc.newServerBuilderForPort(0, InsecureServerCredentials.create())
                .addService(ServerInterceptors.intercept(new FakeInventory(), new AuthorizationCapture()))
                .build().start();
    }

    String tokenUri() {
        return "http://127.0.0.1:" + http.getAddress().getPort() + "/token";
    }

    String graphqlUrl() {
        return "http://127.0.0.1:" + http.getAddress().getPort() + "/graphql";
    }

    String grpcTarget() {
        return "static://127.0.0.1:" + grpc.getPort();
    }

    void product(String id, String name, long price, int stockAvailable) {
        products.put(id, Map.of("id", id, "slug", id + "-slug", "name", name,
                "price", Map.of("amount", price, "currency", "SEK"), "stockAvailable", stockAvailable));
        stock.put(id, stockAvailable);
    }

    void stop() {
        http.stop(0);
        grpc.shutdownNow();
    }

    private void token(HttpExchange exchange) throws IOException {
        String form = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if (!form.contains("grant_type=client_credentials")) {
            respond(exchange, 400, "{\"error\":\"unsupported_grant_type\"}");
            return;
        }
        if (loginServerDown.get()) {
            respond(exchange, 503, "");
            return;
        }
        tokenRequests.incrementAndGet();
        respond(exchange, 200, "{\"access_token\":\"" + SERVICE_TOKEN + "\",\"token_type\":\"Bearer\",\"expires_in\":300}");
    }

    private void graphql(HttpExchange exchange) throws IOException {
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        catalogAuthorizations.add(String.valueOf(authorization));
        if (!("Bearer " + SERVICE_TOKEN).equals(authorization)) {
            respond(exchange, 401, "");
            return;
        }
        if (catalogDown.get()) {
            respond(exchange, 500, "");
            return;
        }
        JsonNode request = JSON.readTree(exchange.getRequestBody());
        List<Object> found = new ArrayList<>();
        request.path("variables").path("ids").forEach(id -> {
            Map<String, Object> product = products.get(id.asString());
            if (product != null) {
                found.add(product);
            }
        });
        respond(exchange, 200, JSON.writeValueAsString(Map.of("data", Map.of("productsByIds", found))));
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private final class AuthorizationCapture implements ServerInterceptor {
        private static final Metadata.Key<String> AUTHORIZATION =
                Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);

        @Override
        public <Q, R> ServerCall.Listener<Q> interceptCall(ServerCall<Q, R> call, Metadata headers,
                ServerCallHandler<Q, R> next) {
            String authorization = headers.get(AUTHORIZATION);
            grpcAuthorizations.add(String.valueOf(authorization));
            if (!("Bearer " + SERVICE_TOKEN).equals(authorization)) {
                call.close(Status.UNAUTHENTICATED, new Metadata());
                return new ServerCall.Listener<>() { };
            }
            return next.startCall(call, headers);
        }
    }

    /** All or nothing, idempotent by order ID, like the real inventory-service. */
    private final class FakeInventory extends InventoryServiceGrpc.InventoryServiceImplBase {
        @Override
        public void reserveStock(ReserveStockRequest request, StreamObserver<ReserveStockResponse> out) {
            Runnable before = beforeNextReserve.getAndSet(null);
            if (before != null) {
                before.run();
            }
            reserve(request, out);
        }

        private synchronized void reserve(ReserveStockRequest request, StreamObserver<ReserveStockResponse> out) {
            reserveCalls.add(request);
            if (inventoryDown.get()) {
                out.onError(Status.UNAVAILABLE.asRuntimeException());
                return;
            }
            List<StockLine> firstLines = reservedLines.putIfAbsent(request.getOrderId(), request.getLinesList());
            if (expiredOrders.contains(request.getOrderId())
                    || firstLines != null && !firstLines.equals(request.getLinesList())) {
                out.onError(Status.FAILED_PRECONDITION.asRuntimeException());
                return;
            }
            ReserveStockResponse response = reservations.computeIfAbsent(request.getOrderId(), orderId -> {
                List<Shortage> shortages = request.getLinesList().stream()
                        .filter(line -> stock.getOrDefault(line.getProductId(), 0) < line.getQuantity())
                        .map(line -> Shortage.newBuilder().setProductId(line.getProductId())
                                .setRequested(line.getQuantity()).setAvailable(stock.getOrDefault(line.getProductId(), 0))
                                .build())
                        .toList();
                if (!shortages.isEmpty()) {
                    return ReserveStockResponse.newBuilder().setResult(ReserveStockResponse.Result.INSUFFICIENT_STOCK)
                            .addAllShortages(shortages).build();
                }
                request.getLinesList().forEach(line -> stock.merge(line.getProductId(), -line.getQuantity(), Integer::sum));
                return ReserveStockResponse.newBuilder().setResult(ReserveStockResponse.Result.RESERVED)
                        .setReservationId(java.util.UUID.randomUUID().toString()).build();
            });
            if (loseNextAnswer.getAndSet(false)) {
                out.onError(Status.UNAVAILABLE.asRuntimeException());
                return;
            }
            out.onNext(response);
            out.onCompleted();
        }

        @Override
        public void releaseStock(ReleaseStockRequest request, StreamObserver<ReleaseStockResponse> out) {
            releasedOrders.add(request.getOrderId());
            out.onNext(ReleaseStockResponse.newBuilder().setReleased(true).build());
            out.onCompleted();
        }
    }
}
