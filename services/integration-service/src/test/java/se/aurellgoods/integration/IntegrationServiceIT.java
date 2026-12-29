package se.aurellgoods.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatusCode;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

/** label.request to label.result through a fake carrier workflow, and the rule that an order never gets two labels. */
@DirtiesContext
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "platform.work.retry-delays=300ms,6s",
        "integration.connect-timeout=1s",
        "integration.read-timeout=4s",
        "integration.booking-window=5500ms",
        "spring.rabbitmq.listener.simple.concurrency=3"
})
class IntegrationServiceIT extends IntegrationITSupport {

    private static final FakeWorkflow WORKFLOW = new FakeWorkflow();
    private static final String LABEL = "{\"trackingNumber\":\"%s\",\"trackingUrl\":\"https://t.example/1\",\"labelUrl\":\"https://l.example/1.pdf\"}";

    @Value("${local.server.port}")
    private int port;

    @Value("${local.management.port}")
    private int managementPort;

    @DynamicPropertySource
    static void workflow(DynamicPropertyRegistry registry) {
        registry.add("integration.workflow-url", WORKFLOW::url);
    }

    @AfterAll
    static void stop() {
        WORKFLOW.stop();
    }

    @Test
    void booksALabelAndAnswersOnTheReplyQueue(CapturedOutput output) {
        WORKFLOW.answers(200, LABEL.formatted("PN100"));
        UUID orderId = UUID.randomUUID();
        send(orderId);

        JsonNode result = result(orderId);
        assertThat(result.path("orderId").asString()).isEqualTo(orderId.toString());
        assertThat(result.path("carrier").asString()).isEqualTo("PostNord");
        assertThat(result.path("trackingNumber").asString()).isEqualTo("PN100");
        assertThat(result.path("trackingUrl").asString()).isEqualTo("https://t.example/1");
        assertThat(result.path("labelUrl").asString()).isEqualTo("https://l.example/1.pdf");
        assertThat(WORKFLOW.lastRequest()).endsWith(request(orderId));
        assertThat(output).contains("PN100").doesNotContain("Åsa", "asa@example.test", "Storgatan", "sig=");
    }

    @Test
    void aRepeatedRequestGetsTheSameLabel() {
        WORKFLOW.answers(200, LABEL.formatted("PN200"));
        UUID orderId = UUID.randomUUID();
        send(orderId);
        assertThat(result(orderId).path("trackingNumber").asString()).isEqualTo("PN200");

        WORKFLOW.answers(200, LABEL.formatted("PN201"));
        send(orderId.toString(), request(orderId), null); // without reply-to: label.result
        assertThat(result(orderId).path("trackingNumber").asString()).isEqualTo("PN200");
        assertThat(WORKFLOW.calls(orderId)).isEqualTo(1);
    }

    @Test
    void aSecondRequestDuringTheBookingWaitsForItsLabel() {
        WORKFLOW.answers(200, LABEL.formatted("PN300"), 600);
        UUID orderId = UUID.randomUUID();
        send(orderId);
        send(orderId);
        send(orderId);

        for (int i = 0; i < 3; i++) {
            assertThat(result(orderId).path("trackingNumber").asString()).isEqualTo("PN300");
        }
        assertThat(WORKFLOW.calls(orderId)).isEqualTo(1);
    }

    @Test
    void anUnavailableCarrierIsRetriedAndThenDeadLettered() {
        WORKFLOW.answers(503, "");
        UUID orderId = UUID.randomUUID();
        send(orderId);

        assertThat(deadLetter(orderId)).isEqualTo("NotBookedException");
        assertThat(WORKFLOW.calls(orderId)).isEqualTo(3);
        assertThat(status(orderId)).as("nothing was booked").isEmpty();

        WORKFLOW.answers(200, LABEL.formatted("PN400"));
        send(orderId); // moved back by an operator
        assertThat(result(orderId).path("trackingNumber").asString()).isEqualTo("PN400");
    }

    @Test
    void aRefusedRequestIsNotRetried() {
        WORKFLOW.answers(422, "");
        UUID orderId = UUID.randomUUID();
        send(orderId);

        assertThat(deadLetter(orderId)).isEqualTo("PermanentFailure");
        assertThat(WORKFLOW.calls(orderId)).isEqualTo(1);
        assertThat(status(orderId)).isEmpty();
    }

    @Test
    void afterAnUnknownOutcomeNothingIsBookedUntilSomeoneHasChecked(CapturedOutput output) {
        WORKFLOW.answers(200, LABEL.formatted("PN500"), 6000); // longer than the read timeout
        UUID orderId = UUID.randomUUID();
        send(orderId);
        assertThat(deadLetter(orderId)).isEqualTo("PermanentFailure");
        assertThat(status(orderId)).containsExactly("UNKNOWN");
        assertThat(output).contains("Order " + orderId + " may or may not have a PostNord label");

        WORKFLOW.answers(200, LABEL.formatted("PN501"));
        send(orderId); // moved back too early
        assertThat(deadLetter(orderId)).isEqualTo("PermanentFailure");
        assertThat(WORKFLOW.calls(orderId)).isEqualTo(1);

        jdbc.update("delete from label_booking where order_id = ?", orderId); // the README's step: nothing was booked
        send(orderId);
        assertThat(result(orderId).path("trackingNumber").asString()).isEqualTo("PN501");
    }

    @Test
    void aLabelWithoutAUsableTrackingNumberMayStillExist() {
        for (String body : new String[] {"{}", "{\"trackingNumber\":\" \"}", LABEL.formatted("9".repeat(65))}) {
            WORKFLOW.answers(200, body);
            UUID orderId = UUID.randomUUID();
            send(orderId);
            assertThat(deadLetter(orderId)).as(body).isEqualTo("PermanentFailure");
            assertThat(status(orderId)).as(body).containsExactly("UNKNOWN");
        }
    }

    @Test
    void linksThatAreNotHttpsAreDropped() {
        WORKFLOW.answers(200, "{\"trackingNumber\":\"PN600\",\"trackingUrl\":\"javascript:alert(1)\",\"labelUrl\":\"https://x y\"}");
        UUID orderId = UUID.randomUUID();
        send(orderId);

        JsonNode result = result(orderId);
        assertThat(result.path("trackingNumber").asString()).isEqualTo("PN600");
        assertThat(result.has("trackingUrl")).isFalse();
        assertThat(result.has("labelUrl")).isFalse();
    }

    /** The service died while the carrier was being asked: RabbitMQ delivers the request again. */
    @Test
    void aBookingLeftBehindByACrashIsNotRepeated() {
        UUID orderId = UUID.randomUUID();
        jdbc.update("insert into label_booking (order_id, status, carrier, started_at) values (?, 'BOOKING', 'PostNord', ?)",
                orderId, Timestamp.from(Instant.now().minus(Duration.ofSeconds(1))));
        send(orderId);

        assertThat(deadLetter(orderId)).isEqualTo("PermanentFailure");
        assertThat(status(orderId)).containsExactly("UNKNOWN");
        assertThat(WORKFLOW.calls(orderId)).isZero();
    }

    @Test
    void malformedRequestsAreDeadLetteredAtOnce() {
        String id = UUID.randomUUID().toString();
        Map.of("junk-1", "not json",
                "junk-2", "{\"orderNumber\":\"SO-1\"}",
                "junk-3", request(UUID.fromString(id)).replace("PostNord", "DHL"),
                "junk-4", "{\"orderId\":\"" + id + "\",\"carrier\":\"PostNord\",\"lines\":[{}]}",
                "junk-5", "{\"orderId\":\"" + id + "\",\"carrier\":\"PostNord\",\"shipTo\":{},\"lines\":[]}")
                .forEach((messageId, body) -> {
                    send(messageId, body, "label.result");
                    assertThat(deadLetter(messageId)).as(body).isEqualTo("PermanentFailure");
                });
        assertThat(WORKFLOW.calls(id)).isZero();
    }

    @Test
    void onlyHealthProbesAnswerWithoutAToken() {
        assertThat(get(port, "/")).isEqualTo(401);
        assertThat(get(managementPort, "/actuator/health/readiness")).isEqualTo(200);
    }

    private static int get(int port, String path) {
        return RestClient.create("http://127.0.0.1:" + port).get().uri(path).retrieve()
                .onStatus(HttpStatusCode::isError, (request, response) -> { }).toBodilessEntity().getStatusCode().value();
    }
}
