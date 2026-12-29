package se.aurellgoods.integration.carrier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import se.aurellgoods.integration.FakeWorkflow;
import se.aurellgoods.integration.IntegrationProperties;
import se.aurellgoods.integration.IntegrationProperties.Carrier;

/** Which answers mean "nothing was booked". Getting this wrong books two labels or none. */
class WorkflowLabelBookerTest {

    private static final byte[] REQUEST = "{\"orderId\":\"order-1\",\"shipTo\":{\"fullName\":\"Åsa\"}}"
            .getBytes(StandardCharsets.UTF_8);

    private final FakeWorkflow workflow = new FakeWorkflow();

    @AfterEach
    void stop() {
        workflow.stop();
    }

    @Test
    void sendsTheRequestAsItIsAndReadsTheLabel() {
        workflow.answers(201, "{\"trackingNumber\":\"PN2\",\"trackingUrl\":\"https://t.example/PN2\",\"new\":1}");

        assertThat(booker(workflow.url()).book(REQUEST))
                .isEqualTo(new LabelBooker.Label("PN2", "https://t.example/PN2", null));
        assertThat(workflow.lastRequest()).isEqualTo("sv=1.0&sig=a%2Bb%2Fc " + new String(REQUEST, StandardCharsets.UTF_8));
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 422})
    void aRefusedRequestBookedNothingAndIsFinal(int status) {
        assertFails(status, "", BookingRefusedException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 404, 429, 503})
    void theseAnswersMeanNothingWasBooked(int status) {
        assertFails(status, "", NotBookedException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {302, 408, 500, 502, 504, FakeWorkflow.HANG_UP})
    void afterTheseALabelMayExist(int status) {
        assertFails(status, "", OutcomeUnknownException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not json", "[]"})
    void aSuccessThatCannotBeReadMayHaveBookedALabel(String body) {
        assertFails(200, body, OutcomeUnknownException.class);
    }

    @Test
    void anAnswerThatTakesTooLongMayHaveBookedALabel() {
        workflow.answers(200, "{\"trackingNumber\":\"PN3\"}", 3000);
        assertThatThrownBy(() -> booker(workflow.url(), Duration.ofSeconds(1)).book(REQUEST))
                .isInstanceOf(OutcomeUnknownException.class);
        assertThat(workflow.calls("order-1")).isEqualTo(1);
    }

    @Test
    void anUnreachableWorkflowBookedNothing() throws IOException {
        int free;
        try (ServerSocket socket = new ServerSocket(0)) {
            free = socket.getLocalPort();
        }
        URI nobody = URI.create("http://127.0.0.1:" + free + "/?sig=secret");
        assertThatThrownBy(() -> booker(nobody).book(REQUEST)).isInstanceOf(NotBookedException.class)
                .hasNoCause().message().doesNotContain("secret");
    }

    @Test
    void theUrlIsRequiredAndTheWindowOutlastsTheTimeouts() {
        assertThatThrownBy(() -> booker(null)).hasMessageContaining("integration.workflow-url");
        assertThatThrownBy(() -> booker(URI.create(""))).hasMessageContaining("integration.workflow-url");
        assertThatThrownBy(() -> new IntegrationProperties(Carrier.SIMULATOR, null, Duration.ofSeconds(5),
                Duration.ofSeconds(30), Duration.ofSeconds(35))).hasMessageContaining("integration.booking-window");
    }

    /** Asked exactly once, whatever happens: the client must never repeat a booking by itself. */
    private void assertFails(int status, String body, Class<? extends Exception> expected) {
        workflow.answers(status, body);
        assertThatThrownBy(() -> booker(workflow.url()).book(REQUEST)).isInstanceOf(expected)
                .message().doesNotContain("sig=", "Åsa");
        assertThat(workflow.calls("order-1")).isEqualTo(1);
    }

    /** A generous timeout, so that a slow machine does not turn an answer into a timeout. */
    private static WorkflowLabelBooker booker(URI url) {
        return booker(url, Duration.ofSeconds(20));
    }

    private static WorkflowLabelBooker booker(URI url, Duration readTimeout) {
        return new WorkflowLabelBooker(new IntegrationProperties(Carrier.WORKFLOW, url, Duration.ofSeconds(5),
                readTimeout, Duration.ofSeconds(30)));
    }
}
