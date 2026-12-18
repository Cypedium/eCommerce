package se.aurellgoods.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpMethod;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

import se.aurellgoods.payment.saga.PaymentSweepJob;

/**
 * The Klarna path end to end against {@link FakeKlarna}: session and payment page link, the status callback, the
 * sweep job (for callbacks that never arrive), authorization, capture after inventory.stock-reserved, and every
 * way a payment fails.
 */
@DirtiesContext
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "payment.provider=klarna",
        "payment.public-base-url=http://payments.example",
        "payment.sweep-interval=1h",
        "platform.outbox.poll-interval=100ms"
})
class KlarnaPaymentIT extends PaymentITSupport {

    static final FakeKlarna KLARNA;

    static {
        try {
            KLARNA = new FakeKlarna();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void klarna(DynamicPropertyRegistry registry) {
        registry.add("payment.klarna.base-url", KLARNA::baseUrl);
        registry.add("payment.klarna.username", () -> FakeKlarna.USERNAME);
        registry.add("payment.klarna.password", () -> FakeKlarna.PASSWORD);
    }

    @Autowired
    PaymentSweepJob sweep;

    @AfterAll
    static void stopKlarna() {
        KLARNA.stop();
    }

    @Test
    void orderPlacedGivesTheShopperKlarnasPaymentPage() {
        UUID orderId = UUID.randomUUID();
        placeOrder(orderId, "anna-sub");
        awaitStatus(orderId, "AWAITING_SHOPPER");

        JsonNode payment = body(call(HttpMethod.GET, "/v1/payments/" + orderId, "anna"));
        assertThat(payment.path("status").asString()).isEqualTo("AWAITING_SHOPPER");
        assertThat(payment.path("amount").path("amount").asLong()).isEqualTo(78_200);
        assertThat(payment.path("nextAction").path("type").asString()).isEqualTo("redirect");
        assertThat(payment.path("nextAction").path("url").asString()).isEqualTo(
                "https://pay.playground.klarna.com/hpp/" + sessionId(orderId));

        assertThat(call(HttpMethod.GET, "/v1/payments/" + orderId, "bertil").getStatusCode().value())
                .as("someone else's payment").isEqualTo(404);
        assertThat(call(HttpMethod.GET, "/v1/payments/" + orderId, null).getStatusCode().value()).isEqualTo(401);
        assertThat(call(HttpMethod.GET, "/v1/payments/" + orderId, "admin").getStatusCode().value()).isEqualTo(403);
        assertThat(call(HttpMethod.GET, "/v1/payments/" + UUID.randomUUID(), "anna").getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.GET, "/v1/payments/not-a-uuid", "anna").getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.GET, "/v1/payments/not-a-uuid", "admin").getStatusCode().value())
                .as("role checked before the ID").isEqualTo(403);

        JsonNode session = lastCall("POST", "/payments/v1/sessions", orderId);
        assertThat(session.path("order_amount").asLong()).isEqualTo(78_200);
        assertThat(session.path("purchase_currency").asString()).isEqualTo("SEK");
        assertThat(session.path("purchase_country").asString()).isEqualTo("SE");
        assertThat(session.path("order_lines")).hasSize(2);
        long lineTax = 0;
        for (JsonNode line : session.path("order_lines")) {
            assertThat(line.path("tax_rate").asInt()).isEqualTo(2500);
            lineTax += line.path("total_tax_amount").asLong();
        }
        assertThat(session.path("order_tax_amount").asLong()).as("VAT sums match").isEqualTo(lineTax).isEqualTo(15_640);
        assertThat(session.path("merchant_reference1").asString()).isEqualTo("SO-100042");

        JsonNode hpp = KLARNA.calls("POST", "/hpp/v1/sessions").getLast().json();
        assertThat(hpp.path("merchant_urls").path("success").asString()).isEqualTo(RETURN_URL + "?orderId=" + orderId);
        assertThat(hpp.path("merchant_urls").path("status_update").asString())
                .startsWith("http://payments.example/v1/webhooks/klarna/" + paymentId(orderId) + "?token=");
        assertThat(hpp.path("options").path("place_order_mode").asString()).isEqualTo("NONE");
    }

    @Test
    void approvalAndStockReservationCaptureOnce() {
        UUID orderId = UUID.randomUUID();
        placeOrder(orderId, "anna-sub");
        awaitStatus(orderId, "AWAITING_SHOPPER");

        KLARNA.shopper(sessionId(orderId), "COMPLETED");
        assertThat(callback(orderId).getStatusCode().value()).isEqualTo(204);
        assertThat(status(orderId)).as("waits for inventory.stock-reserved").isEqualTo("AUTHORIZED");

        stockReserved(orderId);
        awaitStatus(orderId, "CAPTURED");
        callback(orderId);
        sweep.sweep();

        UUID paymentId = paymentId(orderId);
        assertThat(KLARNA.calls("POST", "/ordermanagement/v1/orders/").stream()
                .filter(c -> c.path().endsWith("/captures") && ("capture-" + paymentId).equals(c.idempotencyKey())))
                .singleElement().satisfies(c -> assertThat(c.json().path("captured_amount").asLong()).isEqualTo(78_200));
        assertThat(KLARNA.calls("POST", "/payments/v1/authorizations/auth-" + sessionId(orderId))).hasSize(1);
        assertThat(outbox("payment.captured", orderId)).singleElement().satisfies(event -> assertThat(event)
                .contains("\"orderId\":\"" + orderId + "\"", "\"paymentId\":\"" + paymentId + "\"", "\"amount\":78200"));
        assertThat(body(call(HttpMethod.GET, "/v1/payments/" + orderId, "anna")).has("nextAction")).isFalse();
    }

    @Test
    void sweepFindsApprovalsWithoutCallbackEvenWhenStockCameFirst() {
        UUID orderId = UUID.randomUUID();
        stockReserved(orderId);
        await(() -> Boolean.TRUE.equals(jdbc.queryForObject(
                "select exists (select 1 from reserved_order where order_id = ?)", Boolean.class, orderId)), "marker");
        placeOrder(orderId, "anna-sub");
        awaitStatus(orderId, "AWAITING_SHOPPER");

        KLARNA.shopper(sessionId(orderId), "COMPLETED");
        sweep.sweep();

        assertThat(status(orderId)).isEqualTo("CAPTURED");
    }

    @Test
    void callbackNeedsTheRightSecretButNoToken() {
        UUID orderId = UUID.randomUUID();
        placeOrder(orderId, "anna-sub");
        awaitStatus(orderId, "AWAITING_SHOPPER");
        UUID paymentId = paymentId(orderId);
        int statusChecks = KLARNA.calls("GET", "/hpp/v1/sessions/").size();

        assertThat(call(HttpMethod.POST, "/v1/webhooks/klarna/" + paymentId + "?token=guess", null).getStatusCode().value())
                .isEqualTo(404);
        assertThat(call(HttpMethod.POST, "/v1/webhooks/klarna/" + paymentId, null).getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.POST, "/v1/webhooks/klarna/" + UUID.randomUUID() + "?token=x", null)
                .getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.POST, "/v1/webhooks/klarna/not-a-uuid?token=x", null).getStatusCode().value())
                .isEqualTo(404);
        assertThat(KLARNA.calls("GET", "/hpp/v1/sessions/")).as("Klarna not asked").hasSize(statusChecks);

        assertThat(callback(orderId).getStatusCode().value()).isEqualTo(204);
        assertThat(KLARNA.calls("GET", "/hpp/v1/sessions/")).hasSize(statusChecks + 1);
        assertThat(status(orderId)).isEqualTo("AWAITING_SHOPPER");
    }

    @Test
    void declinedOrCancelledPaymentsFail() {
        UUID declined = UUID.randomUUID();
        UUID cancelled = UUID.randomUUID();
        placeOrder(declined, "anna-sub");
        placeOrder(cancelled, "anna-sub");
        awaitStatus(declined, "AWAITING_SHOPPER");
        awaitStatus(cancelled, "AWAITING_SHOPPER");

        KLARNA.shopper(sessionId(declined), "FAILED");
        KLARNA.shopper(sessionId(cancelled), "CANCELLED");
        callback(declined);
        callback(cancelled);

        JsonNode payment = body(call(HttpMethod.GET, "/v1/payments/" + declined, "anna"));
        assertThat(payment.path("status").asString()).isEqualTo("FAILED");
        assertThat(payment.path("failureReason").asString()).isEqualTo("DECLINED");
        assertThat(payment.has("nextAction")).isFalse();
        assertThat(outbox("payment.failed", declined)).singleElement().satisfies(e -> assertThat(e).contains("\"reason\":\"DECLINED\""));
        assertThat(outbox("payment.failed", cancelled)).singleElement().satisfies(e -> assertThat(e).contains("\"reason\":\"CANCELLED\""));
    }

    @Test
    void fraudRejectionCancelsTheKlarnaOrder() {
        UUID orderId = UUID.randomUUID();
        placeOrder(orderId, "anna-sub");
        awaitStatus(orderId, "AWAITING_SHOPPER");
        KLARNA.fraudStatus = "REJECTED";
        try {
            KLARNA.shopper(sessionId(orderId), "COMPLETED");
            callback(orderId);
        } finally {
            KLARNA.fraudStatus = "ACCEPTED";
        }

        assertThat(status(orderId)).isEqualTo("FAILED");
        assertThat(outbox("payment.failed", orderId)).singleElement().satisfies(e -> assertThat(e).contains("REJECTED"));
        assertThat(KLARNA.calls("POST", "/ordermanagement/v1/orders/").stream().filter(c -> c.path().endsWith("/cancel")))
                .isNotEmpty();
    }

    @Test
    void klarnaOutagesAreRetriedAndRefusalsFail() {
        UUID orderId = UUID.randomUUID();
        KLARNA.down.set(true);
        try {
            placeOrder(orderId, "anna-sub");
            await(() -> "PENDING".equals(status(orderId)), "payment recorded");
            sweep.sweep();
            assertThat(status(orderId)).isEqualTo("PENDING");
            assertThat(body(call(HttpMethod.GET, "/v1/payments/" + orderId, "anna")).has("nextAction")).isFalse();
        } finally {
            KLARNA.down.set(false);
        }
        sweep.sweep();
        assertThat(status(orderId)).isEqualTo("AWAITING_SHOPPER");

        UUID refused = UUID.randomUUID();
        KLARNA.rejectNext.set(true);
        placeOrder(refused, "anna-sub");
        awaitStatus(refused, "FAILED");
        assertThat(outbox("payment.failed", refused)).singleElement().satisfies(e -> assertThat(e).contains("ERROR"));
    }

    @Test
    void unpaidPaymentsExpireAndLateApprovalsAreNotUsed() {
        UUID orderId = UUID.randomUUID();
        placeOrder(orderId, "anna-sub");
        awaitStatus(orderId, "AWAITING_SHOPPER");
        jdbc.update("update payment set order_placed_at = now() - interval '16 minutes' where order_id = ?", orderId);
        KLARNA.shopper(sessionId(orderId), "COMPLETED");

        sweep.sweep();

        assertThat(status(orderId)).isEqualTo("FAILED");
        assertThat(outbox("payment.failed", orderId)).singleElement().satisfies(e -> assertThat(e).contains("EXPIRED"));
        assertThat(KLARNA.calls("POST", "/payments/v1/authorizations/auth-" + sessionId(orderId))).isEmpty();
    }

    @Test
    void anOrderPlacedPastTheDeadlineFailsWithoutASession() {
        UUID orderId = UUID.randomUUID();
        send("order.placed", orderId.toString(), UUID.randomUUID(),
                orderPlaced(orderId, "anna-sub", Instant.now().minus(Duration.ofMinutes(20))));

        awaitStatus(orderId, "FAILED");

        assertThat(outbox("payment.failed", orderId)).singleElement().satisfies(e -> assertThat(e).contains("EXPIRED"));
        assertThat(jdbc.queryForObject("select provider_session_id from payment where order_id = ?", String.class, orderId))
                .isNull();
    }

    @Test
    void duplicateAndMalformedOrderEventsAreIgnored() {
        UUID orderId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        send("order.placed", orderId.toString(), eventId, orderPlaced(orderId, "anna-sub"));
        send("order.placed", orderId.toString(), eventId, orderPlaced(orderId, "anna-sub"));
        send("order.placed", orderId.toString(), UUID.randomUUID(), orderPlaced(orderId, "anna-sub"));
        UUID wrongTotal = UUID.randomUUID();
        send("order.placed", wrongTotal.toString(), UUID.randomUUID(),
                orderPlaced(wrongTotal, "anna-sub").replace("\"amount\":78200", "\"amount\":1"));
        send("order.placed", "x", UUID.randomUUID(), "not json");
        UUID marker = UUID.randomUUID();
        placeOrder(marker, "anna-sub");
        awaitStatus(marker, "AWAITING_SHOPPER");

        assertThat(jdbc.queryForObject("select count(*) from payment where order_id = ?", Integer.class, orderId)).isEqualTo(1);
        assertThat(status(wrongTotal)).isNull();
    }

    private org.springframework.http.ResponseEntity<String> callback(UUID orderId) {
        URI callback = URI.create(KLARNA.statusCallbacks.get(sessionId(orderId)));
        return call(HttpMethod.POST, callback.getRawPath() + "?" + callback.getRawQuery(), null);
    }

    private static JsonNode lastCall(String method, String path, UUID orderId) {
        return KLARNA.calls(method, path).stream().map(FakeKlarna.Call::json)
                .filter(json -> json.path("merchant_reference2").asString().equals(orderId.toString()))
                .reduce((a, b) -> b).orElseThrow();
    }
}
