package se.aurellgoods.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.client.RestClient;

/** The local simulator: its approve/decline page needs no token, and its outcome follows the same state machine. */
@DirtiesContext
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "payment.provider=simulator",
        "payment.public-base-url=http://localhost:8104",
        "payment.sweep-interval=1h",
        "platform.security.public-paths=/v1/webhooks/klarna/**,/v1/test-payments/**"
})
class SimulatorPaymentIT extends PaymentITSupport {

    @Test
    void approvingOnTheTestPageAuthorizesAndStockReservationCaptures() {
        UUID orderId = UUID.randomUUID();
        placeOrder(orderId, "anna-sub");
        awaitStatus(orderId, "AWAITING_SHOPPER");

        String url = body(call(HttpMethod.GET, "/v1/payments/" + orderId, "anna")).path("nextAction").path("url").asString();
        assertThat(url).startsWith("http://localhost:8104/v1/test-payments/sim-");
        String page = url.substring("http://localhost:8104".length());

        ResponseEntity<String> html = call(HttpMethod.GET, page, null);
        assertThat(html.getStatusCode().value()).isEqualTo(200);
        assertThat(html.getBody()).contains("Pay 782.00 SEK", "SO-100042", "no money moves");

        ResponseEntity<String> decided = decide(page, "approve");
        assertThat(decided.getStatusCode().value()).isEqualTo(303);
        assertThat(decided.getHeaders().getLocation()).hasToString(RETURN_URL + "?orderId=" + orderId);
        assertThat(status(orderId)).isEqualTo("AUTHORIZED");
        assertThat(call(HttpMethod.GET, page, null).getStatusCode().value()).as("page closes").isEqualTo(404);

        stockReserved(orderId);
        awaitStatus(orderId, "CAPTURED");
        assertThat(outbox("payment.captured", orderId)).hasSize(1);
    }

    @Test
    void decliningFailsThePayment() {
        UUID orderId = UUID.randomUUID();
        placeOrder(orderId, "bertil-sub");
        awaitStatus(orderId, "AWAITING_SHOPPER");
        String url = body(call(HttpMethod.GET, "/v1/payments/" + orderId, "bertil")).path("nextAction").path("url").asString();

        decide(url.substring("http://localhost:8104".length()), "decline");

        assertThat(status(orderId)).isEqualTo("FAILED");
        assertThat(outbox("payment.failed", orderId)).singleElement().satisfies(e -> assertThat(e).contains("DECLINED"));
        assertThat(call(HttpMethod.GET, "/v1/test-payments/sim-unknown", null).getStatusCode().value()).isEqualTo(404);
        assertThat(decide("/v1/test-payments/sim-unknown", "approve").getStatusCode().value()).isEqualTo(404);
    }

    private ResponseEntity<String> decide(String page, String decision) {
        return RestClient.builder().requestFactory(new SimpleClientHttpRequestFactory()).build().post()
                .uri("http://127.0.0.1:" + httpPort + page)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).body("decision=" + decision)
                .retrieve().onStatus(HttpStatusCode::isError, (req, res) -> { }).toEntity(String.class);
    }
}
