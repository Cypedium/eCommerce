package se.aurellgoods.fulfillment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpMethod;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The local profile's path to "Shipped": payment.captured → pick job → claim → packed → simulated PostNord label. */
@DirtiesContext
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "fulfillment.carrier-simulator=true",
        "platform.work.retry-delays=200ms,400ms",
        "platform.outbox.poll-interval=100ms"
})
class CarrierSimulatorIT extends FulfillmentITSupport {

    static final FakeServices FAKES;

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

    @AfterAll
    static void stopFakes() {
        FAKES.stop();
    }

    @Test
    void aPackedOrderShipsWithASimulatedTrackingNumber() {
        UUID orderId = UUID.randomUUID();
        FAKES.order(orderId.toString(), "SO-300001", "PAYMENT_CAPTURED");
        paymentCaptured(orderId, UUID.randomUUID());
        awaitJob(orderId);

        String job = "/v1/pick-jobs/" + jobId(orderId);
        assertThat(status(HttpMethod.POST, job + "/claim", "walter")).isEqualTo(200);
        assertThat(status(HttpMethod.POST, job + "/packed", "walter")).isEqualTo(200);

        await(() -> !outbox("fulfillment.shipped", orderId).isEmpty(), "fulfillment.shipped");
        assertThat(outbox("fulfillment.shipped", orderId)).singleElement()
                .satisfies(event -> assertThat(event).containsPattern("PN\\d{9}SE").contains("PostNord"));
        assertThat(jdbc.queryForObject("select carrier from shipment where order_id = ?", String.class, orderId))
                .isEqualTo("PostNord");
    }

    @Test
    void malformedLabelRequestsAreDeadLettered() {
        sendWork("label.request", "junk-3", "{\"orderNumber\":\"SO-1\"}");
        assertThat(receive("label.request.dlq", "junk-3").getMessageProperties().<String>getHeader("x-failure"))
                .isEqualTo("PermanentFailure");
    }
}
