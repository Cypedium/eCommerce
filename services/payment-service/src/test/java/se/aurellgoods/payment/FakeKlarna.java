package se.aurellgoods.payment;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Klarna Payments, Hosted Payment Page and Order Management as their API documentation describes them, just enough for
 * payment-service: sessions, session status, authorization, capture, order status and cancel. Answers only the right Basic auth.
 */
final class FakeKlarna {

    static final String USERNAME = "PK_test";
    static final String PASSWORD = "test-password";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    record Call(String method, String path, String body, String idempotencyKey) {
        JsonNode json() {
            return JSON.readTree(body);
        }
    }

    /** How the next capture goes: the status Klarna answers, and whether it took the money anyway. */
    record CaptureAnswer(int status, boolean moneyTaken) {
    }

    final List<Call> calls = new CopyOnWriteArrayList<>();
    final Map<String, String> hppStatus = new ConcurrentHashMap<>();
    final Map<String, String> statusCallbacks = new ConcurrentHashMap<>();
    /** Requests wait for this before they are answered; open unless a test closes it. */
    volatile CountDownLatch answers = new CountDownLatch(0);
    final AtomicBoolean down = new AtomicBoolean();
    final AtomicBoolean rejectNext = new AtomicBoolean();
    /** Status for the next requests, before anything is done; 0 answers normally. */
    final AtomicInteger refuseAll = new AtomicInteger();
    final AtomicInteger orderReadStatus = new AtomicInteger(200);
    final Queue<CaptureAnswer> captureAnswers = new ConcurrentLinkedQueue<>();
    /** The next authorization is made, but the answer is lost. */
    final AtomicBoolean loseNextAuthorization = new AtomicBoolean();
    final AtomicInteger cancelStatus = new AtomicInteger(204);
    private final Map<String, String> ordersByAuthorization = new ConcurrentHashMap<>();
    private final Map<String, String> authorizationBodies = new ConcurrentHashMap<>();
    private final Map<String, Long> capturedAmounts = new ConcurrentHashMap<>();
    volatile String fraudStatus = "ACCEPTED";
    private final AtomicInteger counter = new AtomicInteger();
    private final HttpServer http;

    FakeKlarna() throws IOException {
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/", this::handle);
        http.setExecutor(Executors.newVirtualThreadPerTaskExecutor()); // a held request must not hold the others
        http.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + http.getAddress().getPort();
    }

    void stop() {
        http.stop(0);
    }

    /** What the shopper does on Klarna's page. */
    void shopper(String hppSessionId, String status) {
        hppStatus.put(hppSessionId, status);
    }

    /** The Klarna order made from this session's approval, or null. */
    String orderOf(String hppSessionId) {
        return ordersByAuthorization.get("/payments/v1/authorizations/auth-" + hppSessionId + "/order");
    }

    List<Call> calls(String method, String pathPrefix) {
        return calls.stream().filter(c -> c.method().equals(method) && c.path().startsWith(pathPrefix)).toList();
    }

    private void handle(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String expected = "Basic " + Base64.getEncoder().encodeToString((USERNAME + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        if (!expected.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            respond(exchange, 401, "");
            return;
        }
        calls.add(new Call(method, path, body, exchange.getRequestHeaders().getFirst("Klarna-Idempotency-Key")));
        try {
            answers.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (down.get()) {
            respond(exchange, 503, "");
            return;
        }
        if (refuseAll.get() != 0) {
            respond(exchange, refuseAll.get(), "");
            return;
        }
        if (rejectNext.getAndSet(false)) {
            respond(exchange, 400, "{\"error_code\":\"BAD_VALUE\"}");
            return;
        }
        int n = counter.incrementAndGet();
        if (method.equals("POST") && path.equals("/payments/v1/sessions")) {
            respond(exchange, 200, "{\"session_id\":\"kp-" + n + "\",\"client_token\":\"ct\"}");
        } else if (method.equals("POST") && path.equals("/hpp/v1/sessions")) {
            String sessionId = "hpp-" + n;
            hppStatus.put(sessionId, "WAITING");
            statusCallbacks.put(sessionId, JSON.readTree(body).path("merchant_urls").path("status_update").asString());
            respond(exchange, 201, "{\"session_id\":\"" + sessionId + "\",\"redirect_url\":\"https://pay.playground.klarna.com/hpp/"
                    + sessionId + "\"}");
        } else if (method.equals("GET") && path.startsWith("/hpp/v1/sessions/")) {
            String sessionId = path.substring("/hpp/v1/sessions/".length());
            String status = hppStatus.getOrDefault(sessionId, "ERROR");
            String token = status.equals("COMPLETED") ? ",\"authorization_token\":\"auth-" + sessionId + "\"" : "";
            respond(exchange, 200, "{\"session_id\":\"" + sessionId + "\",\"status\":\"" + status + "\"" + token + "}");
        } else if (method.equals("POST") && path.startsWith("/payments/v1/authorizations/")) {
            String orderId = ordersByAuthorization.computeIfAbsent(path, p -> "kl-order-" + n); // one order per token
            if (!authorizationBodies.computeIfAbsent(path, p -> body).equals(body)) {
                respond(exchange, 409, "{\"error_code\":\"BAD_VALUE\"}");
                return;
            }
            if (loseNextAuthorization.getAndSet(false)) {
                respond(exchange, 503, "");
                return;
            }
            respond(exchange, 200, "{\"order_id\":\"" + orderId + "\",\"fraud_status\":\"" + fraudStatus + "\"}");
        } else if (method.equals("POST") && path.endsWith("/captures")) {
            CaptureAnswer answer = captureAnswers.isEmpty() ? new CaptureAnswer(201, true) : captureAnswers.remove();
            if (answer.moneyTaken()) {
                capturedAmounts.put(path.replace("/captures", ""), JSON.readTree(body).path("captured_amount").asLong());
            }
            respond(exchange, answer.status(), "");
        } else if (method.equals("GET") && path.startsWith("/ordermanagement/v1/orders/")) {
            respond(exchange, orderReadStatus.get(), "{\"captured_amount\":" + capturedAmounts.getOrDefault(path, 0L) + "}");
        } else if (method.equals("POST") && path.endsWith("/cancel")) {
            respond(exchange, cancelStatus.get(), "");
        } else {
            respond(exchange, 404, "");
        }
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
