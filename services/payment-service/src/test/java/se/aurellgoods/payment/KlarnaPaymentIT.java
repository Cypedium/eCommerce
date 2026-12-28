package se.aurellgoods.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpMethod;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;

import se.aurellgoods.payment.payment.PaymentProcessor;
import se.aurellgoods.payment.saga.PaymentSweepJob;
import se.aurellgoods.platform.messaging.Outbox;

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

    @Autowired
    PaymentProcessor processor;

    @MockitoSpyBean
    Outbox outbox;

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
    void approvalAndStockReservationCaptureOnce() throws InterruptedException {
        UUID orderId = UUID.randomUUID();
        placeOrder(orderId, "anna-sub");
        awaitStatus(orderId, "AWAITING_SHOPPER");

        KLARNA.shopper(sessionId(orderId), "COMPLETED");
        assertThat(callback(orderId).getStatusCode().value()).isEqualTo(204);
        assertThat(status(orderId)).as("waits for inventory.stock-reserved").isEqualTo("AUTHORIZED");
        assertThat(outbox("payment.authorized", orderId)).as("before the capture").hasSize(1);

        stockReserved(orderId);
        awaitStatus(orderId, "CAPTURED");
        callback(orderId);
        sweep.sweep();

        UUID paymentId = paymentId(orderId);
        assertThat(KLARNA.calls("POST", "/ordermanagement/v1/orders/").stream()
                .filter(c -> c.path().endsWith("/captures") && ("capture-" + paymentId).equals(c.idempotencyKey())))
                .singleElement().satisfies(c -> assertThat(c.json().path("captured_amount").asLong()).isEqualTo(78_200));
        assertThat(KLARNA.calls("POST", "/payments/v1/authorizations/auth-" + sessionId(orderId))).hasSize(1);
        assertThat(outbox("payment.authorized", orderId)).as("once").singleElement().satisfies(event -> assertThat(event)
                .contains("\"orderId\":\"" + orderId + "\"", "\"paymentId\":\"" + paymentId + "\"", "\"authorizedAt\":\""));
        assertThat(outbox("payment.captured", orderId)).singleElement().satisfies(event -> assertThat(event)
                .contains("\"orderId\":\"" + orderId + "\"", "\"paymentId\":\"" + paymentId + "\"", "\"amount\":78200"));
        assertThat(body(call(HttpMethod.GET, "/v1/payments/" + orderId, "anna")).has("nextAction")).isFalse();
    }

    @Test
    void sweepFindsApprovalsWithoutCallbackEvenWhenStockCameFirst() throws InterruptedException {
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
    void sweepReachesPaymentsBehindManyOlderOpenOnes() throws InterruptedException {
        UUID orderId = approvedWithStock();
        abandonedOlderPayments(100);
        try {
            sweep.sweep();
        } finally {
            jdbc.update("delete from payment where order_number = 'ABANDONED'");
        }

        assertCapturedOnce(orderId);
    }

    /** More orders than workers, so that some of them wait in the queue. */
    @Test
    void aHangingKlarnaDoesNotHoldUpNewOrders() throws InterruptedException {
        List<UUID> orders = Stream.generate(UUID::randomUUID).limit(8).toList();
        KLARNA.answers = new CountDownLatch(1);
        try {
            orders.forEach(orderId -> placeOrder(orderId, "anna-sub"));
            await(() -> orders.stream().allMatch(orderId -> "PENDING".equals(status(orderId))), "all payments recorded");
            assertThat(call(HttpMethod.GET, "/v1/payments/" + orders.getLast(), "anna").getStatusCode().value()).isEqualTo(200);
        } finally {
            KLARNA.answers.countDown();
        }

        sweep.sweep(); // for a call that ran into the read timeout
        orders.forEach(orderId -> awaitStatus(orderId, "AWAITING_SHOPPER"));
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
        assertThat(outbox("payment.authorized", orderId)).isEmpty();
        assertThat(KLARNA.calls("POST", "/ordermanagement/v1/orders/").stream().filter(c -> c.path().endsWith("/cancel")))
                .isNotEmpty();
    }

    @Test
    void klarnaOutagesAreRetriedAndRefusalsFail() throws InterruptedException {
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
        awaitStatus(orderId, "AWAITING_SHOPPER");

        UUID refused = UUID.randomUUID();
        KLARNA.rejectNext.set(true);
        placeOrder(refused, "anna-sub");
        awaitStatus(refused, "FAILED");
        assertThat(outbox("payment.failed", refused)).singleElement().satisfies(e -> assertThat(e).contains("ERROR"));
    }

    @Test
    void unpaidPaymentsExpireBeforeTheOrderDoesAndLateApprovalsAreNotUsed() throws InterruptedException {
        UUID orderId = UUID.randomUUID();
        placeOrder(orderId, "anna-sub");
        awaitStatus(orderId, "AWAITING_SHOPPER");
        jdbc.update("update payment set order_placed_at = now() - interval '14 minutes 5 seconds' where order_id = ?", orderId);
        KLARNA.shopper(sessionId(orderId), "COMPLETED");

        sweep.sweep();

        assertThat(status(orderId)).isEqualTo("FAILED");
        assertThat(outbox("payment.failed", orderId)).singleElement().satisfies(e -> assertThat(e).contains("EXPIRED"));
        assertThat(KLARNA.calls("POST", "/payments/v1/authorizations/auth-" + sessionId(orderId))).isEmpty();
        assertThat(outbox("payment.authorized", orderId)).isEmpty();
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
        awaitStatus(orderId, "AWAITING_SHOPPER"); // handled in parallel with the marker

        assertThat(jdbc.queryForObject("select count(*) from payment where order_id = ?", Integer.class, orderId)).isEqualTo(1);
        assertThat(status(wrongTotal)).isNull();
    }

    /** The pod dies after Klarna took the money, before the commit; the retry comes after the payment deadline. */
    @Test
    void aCrashAfterTheCaptureNeverExpiresAPaidOrder() throws InterruptedException {
        UUID orderId = approvedWithStock();
        doThrow(new IllegalStateException("pod died")).doCallRealMethod()
                .when(outbox).publish(eq("payment.captured"), any(), any(), any());

        assertThatThrownBy(() -> processor.advance(paymentId(orderId))).hasMessage("pod died");
        assertThat(status(orderId)).as("the authorization is kept").isEqualTo("AUTHORIZED");
        passDeadline(orderId);
        sweep.sweep();

        assertCapturedOnce(orderId);
        assertThat(captures(orderId)).as("same idempotency key").hasSize(2)
                .extracting(FakeKlarna.Call::idempotencyKey).containsOnly("capture-" + paymentId(orderId));
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 408, 429, 503})
    void aCaptureThatMayWorkLaterIsRepeatedEvenAfterTheDeadline(int klarnaStatus) {
        UUID orderId = approvedWithStock();
        KLARNA.captureAnswers.add(new FakeKlarna.CaptureAnswer(503, true)); // captured, but we never hear of it
        KLARNA.captureAnswers.add(new FakeKlarna.CaptureAnswer(klarnaStatus, false));

        processor.advance(paymentId(orderId));
        passDeadline(orderId);
        processor.advance(paymentId(orderId));
        assertThat(status(orderId)).isEqualTo("AUTHORIZED");
        processor.advance(paymentId(orderId));

        assertCapturedOnce(orderId);
    }

    @Test
    void aRefusedCaptureCountsAsPaidIfKlarnaHasTheMoney() {
        UUID orderId = approvedWithStock();
        KLARNA.captureAnswers.add(new FakeKlarna.CaptureAnswer(503, true));
        KLARNA.captureAnswers.add(new FakeKlarna.CaptureAnswer(403, false));

        processor.advance(paymentId(orderId));
        processor.advance(paymentId(orderId));

        assertCapturedOnce(orderId);
        assertThat(cancels(orderId)).isEmpty();
    }

    @Test
    void aRefusedCaptureFailsAndIsCancelledIfKlarnaHasNoMoney() {
        UUID orderId = approvedWithStock();
        KLARNA.captureAnswers.add(new FakeKlarna.CaptureAnswer(403, false));

        processor.advance(paymentId(orderId));

        assertThat(status(orderId)).isEqualTo("FAILED");
        assertThat(outbox("payment.failed", orderId)).singleElement().satisfies(e -> assertThat(e).contains("ERROR"));
        assertThat(outbox("payment.captured", orderId)).isEmpty();
        assertThat(cancels(orderId)).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 503})
    void aRefusedCaptureWaitsWhileKlarnaCannotSayIfItIsPaid(int orderReadStatus) {
        UUID orderId = approvedWithStock();
        KLARNA.captureAnswers.add(new FakeKlarna.CaptureAnswer(403, true));
        KLARNA.orderReadStatus.set(orderReadStatus);
        try {
            processor.advance(paymentId(orderId));
        } finally {
            KLARNA.orderReadStatus.set(200);
        }
        assertThat(status(orderId)).isEqualTo("AUTHORIZED");
        assertThat(outbox("payment.failed", orderId)).isEmpty();

        processor.advance(paymentId(orderId));

        assertCapturedOnce(orderId);
    }

    @Test
    void aLostAuthorizationAnswerIsAskedForAgain() {
        UUID orderId = approvedWithStock();
        KLARNA.loseNextAuthorization.set(true);

        processor.advance(paymentId(orderId));
        assertThat(status(orderId)).isEqualTo("AWAITING_SHOPPER");
        processor.advance(paymentId(orderId));

        assertCapturedOnce(orderId);
        assertThat(captures(orderId)).as("the order Klarna had already made").singleElement()
                .satisfies(c -> assertThat(c.path()).contains(KLARNA.orderOf(sessionId(orderId))));
        assertThat(authorizationToken(orderId)).isNull();
    }

    @Test
    void aLostAuthorizationIsCancelledAfterTheDeadlineOnceKlarnaAnswers() throws InterruptedException {
        UUID orderId = approvedWithStock();
        KLARNA.loseNextAuthorization.set(true);
        processor.advance(paymentId(orderId));
        passDeadline(orderId);

        KLARNA.down.set(true);
        try {
            sweep.sweep();
        } finally {
            KLARNA.down.set(false);
        }
        assertThat(status(orderId)).as("the order does not wait for Klarna").isEqualTo("FAILED");
        assertThat(outbox("payment.failed", orderId)).singleElement().satisfies(e -> assertThat(e).contains("EXPIRED"));

        KLARNA.cancelStatus.set(503);
        try {
            sweep.sweep();
        } finally {
            KLARNA.cancelStatus.set(204);
        }
        assertThat(authorizationToken(orderId)).as("not cancelled yet").isNotNull();
        int authorizations = authorizations(orderId);
        sweep.sweep();
        sweep.sweep();

        assertThat(cancels(orderId)).as("one failed, one done, none after").hasSize(2).allSatisfy(c ->
                assertThat(c.path()).contains(KLARNA.orderOf(sessionId(orderId))));
        assertThat(authorizations(orderId)).as("the Klarna order is known by now").isEqualTo(authorizations);
        assertThat(authorizationToken(orderId)).isNull();
        assertThat(outbox("payment.failed", orderId)).hasSize(1);
        assertThat(outbox("payment.authorized", orderId)).isEmpty();
        assertThat(outbox("payment.captured", orderId)).isEmpty();
    }

    /** The pod dies after Klarna made the order, before the commit; nobody looks again until after the deadline. */
    @Test
    void aCrashDuringTheAuthorizationLeavesNothingOpenAtKlarna() throws InterruptedException {
        UUID orderId = approvedWithStock();
        doThrow(new IllegalStateException("pod died")).doCallRealMethod()
                .when(outbox).publish(eq("payment.authorized"), any(), any(), any());
        assertThatThrownBy(() -> processor.advance(paymentId(orderId))).hasMessage("pod died");
        passDeadline(orderId);

        sweep.sweep();

        assertThat(status(orderId)).isEqualTo("FAILED");
        assertThat(cancels(orderId)).singleElement()
                .satisfies(c -> assertThat(c.path()).contains(KLARNA.orderOf(sessionId(orderId))));
    }

    /** As left by a pod of the previous version during a rolling deployment. */
    @Test
    void anAuthorizationInUseIsNeverCancelled() throws InterruptedException {
        UUID orderId = UUID.randomUUID();
        placeOrder(orderId, "anna-sub");
        awaitStatus(orderId, "AWAITING_SHOPPER");
        KLARNA.shopper(sessionId(orderId), "COMPLETED");
        callback(orderId);
        assertThat(status(orderId)).isEqualTo("AUTHORIZED");
        jdbc.update("update payment set authorization_token = 'left-behind' where order_id = ?", orderId);

        sweep.sweep();
        assertThat(status(orderId)).isEqualTo("AUTHORIZED");
        assertThat(authorizationToken(orderId)).isNull();
        stockReserved(orderId);
        awaitStatus(orderId, "CAPTURED");

        assertThat(cancels(orderId)).isEmpty();
    }

    @Test
    void aRefusalEndsTheSearchForALostAuthorization() throws InterruptedException {
        UUID orderId = approvedWithStock();
        KLARNA.loseNextAuthorization.set(true);
        processor.advance(paymentId(orderId));
        passDeadline(orderId);
        KLARNA.refuseAll.set(404); // the token is older than Klarna's 60 minutes
        try {
            processor.advance(paymentId(orderId));
        } finally {
            KLARNA.refuseAll.set(0);
        }
        int authorizations = authorizations(orderId);

        sweep.sweep();

        assertThat(status(orderId)).isEqualTo("FAILED");
        assertThat(authorizationToken(orderId)).isNull();
        assertThat(authorizations(orderId)).as("not asked again").isEqualTo(authorizations);
    }

    @Test
    void wrongCredentialsDoNotFailOpenPayments() {
        UUID orderId = UUID.randomUUID();
        placeOrder(orderId, "anna-sub");
        awaitStatus(orderId, "AWAITING_SHOPPER");
        KLARNA.refuseAll.set(401);
        try {
            processor.advance(paymentId(orderId));
        } finally {
            KLARNA.refuseAll.set(0);
        }

        assertThat(status(orderId)).isEqualTo("AWAITING_SHOPPER");
        assertThat(outbox("payment.failed", orderId)).isEmpty();
    }

    /** Stock reserved and the shopper's approval at Klarna, but payment-service has not noticed the approval yet. */
    private UUID approvedWithStock() {
        UUID orderId = UUID.randomUUID();
        stockReserved(orderId);
        await(() -> Boolean.TRUE.equals(jdbc.queryForObject(
                "select exists (select 1 from reserved_order where order_id = ?)", Boolean.class, orderId)), "marker");
        placeOrder(orderId, "anna-sub");
        awaitStatus(orderId, "AWAITING_SHOPPER");
        KLARNA.shopper(sessionId(orderId), "COMPLETED");
        return orderId;
    }

    /** Shoppers who left Klarna's page open, before every other payment. */
    private void abandonedOlderPayments(int count) {
        for (int i = 0; i < count; i++) {
            UUID id = UUID.randomUUID();
            KLARNA.shopper("abandoned-" + id, "WAITING");
            jdbc.update("""
                    insert into payment (id, order_id, order_number, customer_id, amount, currency, return_url, status,
                        provider, provider_session_id, callback_token, order_placed_at, created_at, updated_at)
                    values (?, ?, 'ABANDONED', 'bertil-sub', 100, 'SEK', ?, 'AWAITING_SHOPPER', 'klarna', ?, 'secret',
                        now(), now() - interval '10 minutes', now())""",
                    id, UUID.randomUUID(), RETURN_URL, "abandoned-" + id);
        }
    }

    private String authorizationToken(UUID orderId) {
        return jdbc.queryForObject("select authorization_token from payment where order_id = ?", String.class, orderId);
    }

    private int authorizations(UUID orderId) {
        return KLARNA.calls("POST", "/payments/v1/authorizations/auth-" + sessionId(orderId)).size();
    }

    private void passDeadline(UUID orderId) {
        jdbc.update("update payment set order_placed_at = now() - interval '16 minutes' where order_id = ?", orderId);
    }

    private void assertCapturedOnce(UUID orderId) {
        assertThat(status(orderId)).isEqualTo("CAPTURED");
        assertThat(outbox("payment.captured", orderId)).hasSize(1);
        assertThat(outbox("payment.failed", orderId)).isEmpty();
    }

    private List<FakeKlarna.Call> captures(UUID orderId) {
        return orderCalls(orderId, "/captures");
    }

    private List<FakeKlarna.Call> cancels(UUID orderId) {
        return orderCalls(orderId, "/cancel");
    }

    private List<FakeKlarna.Call> orderCalls(UUID orderId, String action) {
        String klarnaOrder = jdbc.queryForObject("select provider_order_id from payment where order_id = ?",
                String.class, orderId);
        return KLARNA.calls("POST", "/ordermanagement/v1/orders/" + klarnaOrder + action);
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
