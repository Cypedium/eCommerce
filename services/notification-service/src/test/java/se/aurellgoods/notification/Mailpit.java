package se.aurellgoods.notification;

import java.util.List;
import java.util.stream.StreamSupport;

import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import se.aurellgoods.testsupport.Containers;

/** Reads what the test mail server received, and makes it refuse recipients (its "chaos" setting). */
final class Mailpit {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final RestClient api = RestClient.create("http://" + Containers.mailpit().getHost() + ":"
            + Containers.mailpit().getMappedPort(Containers.MAILPIT_API_PORT) + "/api/v1");

    /** Every email to this address, with HTML and Text. */
    List<JsonNode> to(String address) {
        JsonNode found = get("/search?query=to:\"{address}\"", address).path("messages");
        return StreamSupport.stream(found.spliterator(), false)
                .map(message -> get("/message/{id}", message.path("ID").asString())).toList();
    }

    /** Answers every recipient with this SMTP code, for example 451 (try later) or 550 (no such address). */
    void refuseRecipients(int smtpCode) {
        chaos("{\"Recipient\":{\"ErrorCode\":" + smtpCode + ",\"Probability\":100}}");
    }

    void acceptRecipients() {
        chaos("{}");
    }

    private void chaos(String triggers) {
        api.put().uri("/chaos").contentType(MediaType.APPLICATION_JSON).body(triggers).retrieve().toBodilessEntity();
    }

    private JsonNode get(String uri, String variable) {
        return JSON.readTree(api.get().uri(uri, variable).retrieve().body(String.class));
    }
}
