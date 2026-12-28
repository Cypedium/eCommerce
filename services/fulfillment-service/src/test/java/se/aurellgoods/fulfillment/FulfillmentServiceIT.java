package se.aurellgoods.fulfillment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpMethod;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import se.aurellgoods.fulfillment.messaging.WorkPublisher;
import se.aurellgoods.fulfillment.shipment.ShipmentService;

/**
 * fulfillment-service without the carrier simulator: payment.captured to pick job (with order-service and catalog
 * fakes), the warehouse API, label.request on packing, label.result to fulfillment.shipped, and the retry and
 * dead-letter rules of the RabbitMQ work queues.
 */
@DirtiesContext
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "fulfillment.carrier-simulator=false",
        "fulfillment.retry-delays=200ms,400ms",
        "platform.outbox.poll-interval=100ms"
})
class FulfillmentServiceIT extends FulfillmentITSupport {

    static final FakeServices FAKES;

    @Autowired
    AmqpAdmin admin;

    @Autowired
    WorkPublisher publisher;

    @Autowired
    ShipmentService shipments;

    @Autowired
    TransactionTemplate transaction;

    static {
        try {
            FAKES = new FakeServices();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void fakes(DynamicPropertyRegistry registry) {
        services(registry, FAKES);
    }

    @BeforeAll
    static void catalog() {
        FAKES.skus.put("prod-1", "MUG-001");
    }

    @AfterAll
    static void stopFakes() {
        FAKES.stop();
    }

    // ---- security ----

    @Test
    void everyEndpointNeedsATokenAndTheRightRole() {
        String job = "/v1/pick-jobs/" + UUID.randomUUID();
        assertThat(status(HttpMethod.GET, "/v1/pick-jobs", null)).isEqualTo(401);
        assertThat(status(HttpMethod.POST, job + "/claim", null)).isEqualTo(401);
        assertThat(status(HttpMethod.GET, "/v1/pick-jobs", "garbage")).isEqualTo(401);
        assertThat(status(HttpMethod.GET, "/v1/pick-jobs", "anna")).isEqualTo(403);
        assertThat(status(HttpMethod.POST, job + "/claim", "anna")).isEqualTo(403);
        assertThat(status(HttpMethod.POST, job + "/claim", "admin")).as("admins watch, workers pick").isEqualTo(403);
        assertThat(status(HttpMethod.POST, job + "/packed", "admin")).isEqualTo(403);
        assertThat(status(HttpMethod.POST, job + "/release", null)).isEqualTo(401);
        assertThat(status(HttpMethod.POST, job + "/release", "anna")).isEqualTo(403);
        assertThat(status(HttpMethod.POST, job + "/release", "admin")).as("allowed, but unknown").isEqualTo(404);
        assertThat(status(HttpMethod.GET, "/v1/pick-jobs", "admin")).isEqualTo(200);
        assertThat(status(HttpMethod.GET, "/v1/pick-jobs", "wanda")).isEqualTo(200);
    }

    // ---- pick jobs from payment.captured ----

    @Test
    void paymentCapturedOpensOnePickJobWithSkusAndTheAddress() {
        UUID orderId = paidOrder("SO-200001");
        UUID eventId = UUID.randomUUID();
        paymentCaptured(orderId, eventId);
        paymentCaptured(orderId, eventId);
        paymentCaptured(orderId, UUID.randomUUID());

        awaitJob(orderId);
        await(() -> FAKES.orderCalls(orderId.toString()) >= 1, "order read");

        assertThat(jdbc.queryForObject("select count(*) from pick_job where order_id = ?", Integer.class, orderId))
                .isEqualTo(1);
        JsonNode job = queued(orderId);
        assertThat(job.path("status").asString()).isEqualTo("OPEN");
        assertThat(job.path("orderNumber").asString()).isEqualTo("SO-200001");
        assertThat(job.has("claimedBy")).isFalse();
        assertThat(job.path("lines").get(0).path("sku").asString()).isEqualTo("MUG-001");
        assertThat(job.path("lines").get(0).path("quantity").asInt()).isEqualTo(2);
        assertThat(job.path("lines").get(1).path("sku").asString()).as("left the catalog").isEmpty();
        assertThat(job.path("shippingAddress").path("city").asString()).isEqualTo("Stockholm");
        assertThat(FAKES.authorizations).isNotEmpty().allMatch(("Bearer " + FakeServices.SERVICE_TOKEN)::equals);
    }

    @Test
    void orderServiceOutagesAreRetriedThenDeadLettered() {
        UUID recovers = paidOrder("SO-200002");
        FAKES.failOrder(recovers.toString(), 2);
        paymentCaptured(recovers, UUID.randomUUID());
        awaitJob(recovers);
        assertThat(FAKES.orderCalls(recovers.toString())).as("third attempt").isEqualTo(3);

        UUID staysDown = paidOrder("SO-200003");
        FAKES.failOrder(staysDown.toString(), 100);
        paymentCaptured(staysDown, UUID.randomUUID());
        Message dead = receive("fulfillment.pick.dlq", staysDown.toString());

        assertThat(FAKES.orderCalls(staysDown.toString())).isEqualTo(3);
        assertThat(dead.getMessageProperties().<String>getHeader("x-failure")).isEqualTo("DependencyUnavailableException");
        assertThat(new String(dead.getBody(), StandardCharsets.UTF_8)).contains(staysDown.toString());
        assertThat(jobStatus(staysDown)).isNull();
    }

    @Test
    void unknownOrdersAndMalformedWorkAreDeadLetteredWithoutRetries() {
        UUID unknown = UUID.randomUUID();
        sendWork("fulfillment.pick", unknown.toString(), "{\"orderId\":\"" + unknown + "\"}");
        Message dead = receive("fulfillment.pick.dlq", unknown.toString());
        assertThat(dead.getMessageProperties().<String>getHeader("x-failure")).isEqualTo("PermanentFailure");
        assertThat(FAKES.orderCalls(unknown.toString())).isEqualTo(1);

        sendWork("fulfillment.pick", "junk-1", "not json");
        assertThat(receive("fulfillment.pick.dlq", "junk-1").getMessageProperties().<String>getHeader("x-failure"))
                .isEqualTo("PermanentFailure");
    }

    @Test
    void malformedEventsAreSkippedAndCancelledOrdersGetNoJob() {
        send("payment.captured", "x", UUID.randomUUID(), "not json");
        send("payment.captured", "x", UUID.randomUUID(), "{\"orderId\":\"not-a-uuid\"}");

        UUID cancelled = UUID.randomUUID();
        FAKES.order(cancelled.toString(), "SO-200004", "CANCELLED");
        paymentCaptured(cancelled, UUID.randomUUID());
        UUID paid = paidOrder("SO-200005");
        paymentCaptured(paid, UUID.randomUUID());

        awaitJob(paid);
        assertThat(FAKES.orderCalls(cancelled.toString())).as("read once, then dropped").isEqualTo(1);
        assertThat(jobStatus(cancelled)).isNull();
    }

    // ---- the warehouse API ----

    @Test
    void oneWorkerClaimsAndPacksAJob() {
        UUID orderId = openJob("SO-200006");
        String job = "/v1/pick-jobs/" + jobId(orderId);

        JsonNode claimed = body(call(HttpMethod.POST, job + "/claim", "wanda"));
        assertThat(claimed.path("status").asString()).isEqualTo("CLAIMED");
        assertThat(claimed.path("claimedBy").asString()).isEqualTo("wanda-sub");
        assertThat(status(HttpMethod.POST, job + "/claim", "wanda")).as("already hers").isEqualTo(200);
        assertThat(status(HttpMethod.POST, job + "/claim", "walter")).isEqualTo(409);
        assertThat(status(HttpMethod.POST, job + "/packed", "walter")).isEqualTo(409);
        assertThat(queued(orderId).path("status").asString()).isEqualTo("CLAIMED");

        JsonNode packed = body(call(HttpMethod.POST, job + "/packed", "wanda"));
        assertThat(packed.path("status").asString()).isEqualTo("PACKED");
        assertThat(status(HttpMethod.POST, job + "/packed", "wanda")).as("idempotent").isEqualTo(200);
        assertThat(status(HttpMethod.POST, job + "/claim", "walter")).isEqualTo(409);

        assertThat(outbox("fulfillment.packed", orderId)).singleElement()
                .satisfies(event -> assertThat(event).contains(jobId(orderId)));
        assertThat(body(call(HttpMethod.GET, "/v1/pick-jobs", "wanda")).findValuesAsString("orderId"))
                .doesNotContain(orderId.toString());
    }

    @Test
    void unclaimedJobsCannotBePackedAndUnknownJobsAre404() {
        UUID orderId = openJob("SO-200007");
        assertThat(status(HttpMethod.POST, "/v1/pick-jobs/" + jobId(orderId) + "/packed", "wanda")).isEqualTo(409);
        assertThat(status(HttpMethod.POST, "/v1/pick-jobs/" + UUID.randomUUID() + "/claim", "wanda")).isEqualTo(404);
        assertThat(status(HttpMethod.POST, "/v1/pick-jobs/nope/packed", "wanda")).isEqualTo(404);
        assertThat(status(HttpMethod.POST, "/v1/pick-jobs/nope/claim", "admin")).as("role checked before the ID")
                .isEqualTo(403);
    }

    @Test
    void concurrentClaimsLetExactlyOneWorkerWin() throws Exception {
        UUID orderId = openJob("SO-200008");
        String claim = "/v1/pick-jobs/" + jobId(orderId) + "/claim";
        CountDownLatch start = new CountDownLatch(1);
        List<CompletableFuture<Integer>> claims = List.of("wanda", "walter").stream()
                .map(worker -> CompletableFuture.supplyAsync(() -> {
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return status(HttpMethod.POST, claim, worker);
                }))
                .toList();
        start.countDown();

        assertThat(claims.stream().map(CompletableFuture::join).toList()).containsExactlyInAnyOrder(200, 409);
    }

    @Test
    void aReleasedJobCanBeClaimedByAnotherWorker() {
        UUID orderId = openJob("SO-200017");
        String job = "/v1/pick-jobs/" + jobId(orderId);
        assertThat(status(HttpMethod.POST, job + "/release", "wanda")).as("already open").isEqualTo(200);
        assertThat(status(HttpMethod.POST, job + "/claim", "wanda")).isEqualTo(200);

        assertThat(status(HttpMethod.POST, job + "/release", "walter")).as("not his job").isEqualTo(409);
        JsonNode released = body(call(HttpMethod.POST, job + "/release", "wanda"));

        assertThat(released.path("status").asString()).isEqualTo("OPEN");
        assertThat(released.has("claimedBy")).isFalse();
        assertThat(status(HttpMethod.POST, job + "/packed", "wanda")).as("no longer hers").isEqualTo(409);
        assertThat(status(HttpMethod.POST, job + "/claim", "walter")).isEqualTo(200);
        assertThat(status(HttpMethod.POST, job + "/packed", "walter")).isEqualTo(200);
        assertThat(status(HttpMethod.POST, job + "/release", "admin")).as("packed").isEqualTo(409);
        assertThat(jobStatus(orderId)).isEqualTo("PACKED");
    }

    @Test
    void anAdminCanReleaseAnyonesJob() {
        UUID orderId = openJob("SO-200018");
        String job = "/v1/pick-jobs/" + jobId(orderId);
        assertThat(status(HttpMethod.POST, job + "/claim", "wanda")).isEqualTo(200);

        assertThat(status(HttpMethod.POST, job + "/release", "admin")).isEqualTo(200);

        assertThat(jobStatus(orderId)).isEqualTo("OPEN");
        assertThat(status(HttpMethod.POST, job + "/claim", "walter")).isEqualTo(200);
    }

    // ---- label request and shipment ----

    @Test
    void packingRequestsALabelAndItsResultShipsTheOrderOnce() {
        UUID orderId = packedOrder("SO-200009");

        Message request = receive("label.request", orderId.toString());
        assertThat(request.getMessageProperties().getReplyTo()).isEqualTo("label.result");
        JsonNode body = json.readTree(request.getBody());
        assertThat(body.path("orderNumber").asString()).isEqualTo("SO-200009");
        assertThat(body.path("carrier").asString()).isEqualTo("PostNord");
        assertThat(body.path("shipTo").path("fullName").asString()).isEqualTo("Anna Andersson");
        assertThat(body.path("shipTo").has("phone")).isFalse();
        assertThat(body.path("lines").get(0).path("sku").asString()).isEqualTo("MUG-001");

        String result = "{\"orderId\":\"" + orderId + "\",\"carrier\":\"PostNord\",\"trackingNumber\":\"PN123456789SE\","
                + "\"trackingUrl\":\"https://tracking.example/PN123456789SE\"}";
        sendWork("label.result", orderId.toString(), result);
        sendWork("label.result", orderId.toString(), result);
        // One consumer takes label.result in order: once this marker is dead-lettered, the duplicate was handled.
        UUID marker = UUID.randomUUID();
        sendWork("label.result", marker.toString(), "{\"orderId\":\"" + marker + "\"}");
        receive("label.result.dlq", marker.toString());

        assertThat(outbox("fulfillment.shipped", orderId)).singleElement().satisfies(event -> assertThat(event)
                .contains("PN123456789SE", "PostNord", "https://tracking.example/PN123456789SE"));
        assertThat(jdbc.queryForObject("select tracking_number from shipment where order_id = ?", String.class, orderId))
                .isEqualTo("PN123456789SE");
    }

    @Test
    void unsafeLinksAreDroppedAndBadResultsDeadLettered() {
        UUID orderId = packedOrder("SO-200010");
        sendWork("label.result", orderId.toString(), "{\"orderId\":\"" + orderId
                + "\",\"carrier\":\"PostNord\",\"trackingNumber\":\"PN000000001SE\",\"trackingUrl\":\"http://evil.example\"}");
        await(() -> !outbox("fulfillment.shipped", orderId).isEmpty(), "fulfillment.shipped");
        assertThat(outbox("fulfillment.shipped", orderId).getFirst()).doesNotContain("trackingUrl");

        UUID notPacked = openJob("SO-200011");
        sendWork("label.result", notPacked.toString(), "{\"orderId\":\"" + notPacked
                + "\",\"carrier\":\"PostNord\",\"trackingNumber\":\"PN000000002SE\"}");
        assertThat(receive("label.result.dlq", notPacked.toString()).getMessageProperties().<String>getHeader("x-failure"))
                .isEqualTo("PermanentFailure");

        UUID unknown = UUID.randomUUID();
        sendWork("label.result", unknown.toString(), "{\"orderId\":\"" + unknown
                + "\",\"carrier\":\"PostNord\",\"trackingNumber\":\"PN000000003SE\"}");
        receive("label.result.dlq", unknown.toString());
        sendWork("label.result", "junk-2", "{\"orderId\":\"" + UUID.randomUUID() + "\",\"carrier\":\"PostNord\"}");
        receive("label.result.dlq", "junk-2");
        assertThat(jdbc.queryForObject("select count(*) from shipment where order_id in (?, ?)", Integer.class,
                notPacked, unknown)).isZero();
    }

    @Test
    void concurrentLabelResultsShipTheOrderOnce() {
        UUID orderId = packedOrder("SO-200014");

        CompletableFuture<Boolean> second = transaction.execute(status -> {
            assertThat(shipments.labelBooked(orderId, "PostNord", "PN000000014SE", null, null)).isTrue();
            CompletableFuture<Boolean> waiting = CompletableFuture.supplyAsync(
                    () -> shipments.labelBooked(orderId, "PostNord", "PN000000015SE", null, null));
            await(() -> jdbc.queryForObject("select count(*) from pg_locks where not granted", Integer.class) > 0,
                    "the second result to wait for the first");
            return waiting;
        });

        assertThat(second.join()).as("already shipped").isFalse();
        assertThat(outbox("fulfillment.shipped", orderId)).singleElement()
                .satisfies(event -> assertThat(event).contains("PN000000014SE"));
    }

    // ---- dead letters ----

    @Test
    void aDeadLetterThatIsMovedBackGetsAllItsAttemptsAgain() {
        UUID orderId = paidOrder("SO-200016");
        FAKES.failOrder(orderId.toString(), 3);
        paymentCaptured(orderId, UUID.randomUUID());
        Message dead = receive("fulfillment.pick.dlq", orderId.toString());

        FAKES.failOrder(orderId.toString(), 2);
        rabbit.send("", "fulfillment.pick", dead);

        awaitJob(orderId);
        assertThat(FAKES.orderCalls(orderId.toString())).as("three attempts, twice").isEqualTo(6);
    }

    @Test
    void anOrderThatDoesNotFitTheTableIsDeadLettered() {
        UUID orderId = paidOrder("SO-longer-than-twenty-characters");
        paymentCaptured(orderId, UUID.randomUUID());

        assertThat(receive("fulfillment.pick.dlq", orderId.toString()).getMessageProperties().<String>getHeader("x-failure"))
                .isEqualTo("DataIntegrityViolationException");
        assertThat(jobStatus(orderId)).isNull();
    }

    // ---- missing queues ----

    @Test
    void aDeletedLabelQueueIsDeclaredAgainAndTheLabelStillRequested() {
        UUID orderId = openJob("SO-200012");
        admin.deleteQueue("label.request");

        pack(orderId);

        await(() -> admin.getQueueInfo("label.request") != null, "label.request declared again");
        receive("label.request", orderId.toString());
    }

    @Test
    void deletedRetryAndDeadLetterQueuesLoseNoWork() {
        admin.deleteQueue("fulfillment.pick.retry.1");
        UUID recovers = paidOrder("SO-200013");
        FAKES.failOrder(recovers.toString(), 1);
        paymentCaptured(recovers, UUID.randomUUID());
        awaitJob(recovers);

        admin.deleteQueue("label.result.dlq");
        sendWork("label.result", "junk-4", "not json");
        await(() -> admin.getQueueInfo("label.result.dlq") != null, "dead-letter queue declared again");
        receive("label.result.dlq", "junk-4");
    }

    @Test
    void aDeletedDeadLetterExchangeLosesNoWork() {
        admin.deleteExchange("work.dead-letter");
        sendWork("label.result", "junk-5", "not json");
        receive("label.result.dlq", "junk-5");
    }

    @Test
    void sendingToAQueueNobodyDeclaresFails() {
        assertThatThrownBy(() -> publisher.send("no.such.queue", "m-1", Map.of("orderId", "x"), null))
                .isInstanceOf(AmqpException.class).hasMessageContaining("no.such.queue");
    }

    // ---- helpers ----

    private UUID paidOrder(String number) {
        UUID orderId = UUID.randomUUID();
        FAKES.order(orderId.toString(), number, "PAYMENT_CAPTURED");
        return orderId;
    }

    private UUID openJob(String number) {
        UUID orderId = paidOrder(number);
        paymentCaptured(orderId, UUID.randomUUID());
        awaitJob(orderId);
        return orderId;
    }

    private UUID packedOrder(String number) {
        UUID orderId = openJob(number);
        pack(orderId);
        return orderId;
    }

    private void pack(UUID orderId) {
        String job = "/v1/pick-jobs/" + jobId(orderId);
        assertThat(status(HttpMethod.POST, job + "/claim", "wanda")).isEqualTo(200);
        assertThat(status(HttpMethod.POST, job + "/packed", "wanda")).isEqualTo(200);
    }

    private JsonNode queued(UUID orderId) {
        for (JsonNode job : body(call(HttpMethod.GET, "/v1/pick-jobs", "wanda"))) {
            if (job.path("orderId").asString().equals(orderId.toString())) {
                return job;
            }
        }
        throw new AssertionError("Order " + orderId + " is not in the pick queue");
    }
}
