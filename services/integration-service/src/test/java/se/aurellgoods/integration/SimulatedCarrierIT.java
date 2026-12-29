package se.aurellgoods.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;

/** The local profile: labels without a carrier workflow. */
@DirtiesContext
@ActiveProfiles("local")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "management.server.port=0")
class SimulatedCarrierIT extends IntegrationITSupport {

    @Test
    void answersWithAMadeUpTrackingNumberAndNoLinks() {
        UUID orderId = UUID.randomUUID();
        send(orderId);

        JsonNode result = result(orderId);
        assertThat(result.path("trackingNumber").asString()).matches("PN\\d{9}SE");
        assertThat(result.has("trackingUrl")).isFalse();
        assertThat(status(orderId)).containsExactly("BOOKED");
    }
}
