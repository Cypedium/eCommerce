package se.aurellgoods.platform.messaging;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.Headers;

/** Kafka headers the outbox relay puts on every event. The record key is the aggregate ID (e.g. orderId). */
public final class EventHeaders {

    public static final String EVENT_ID = "event-id";
    public static final String EVENT_TYPE = "event-type";
    public static final String OCCURRED_AT = "occurred-at";

    private EventHeaders() {
    }

    /** The event ID to pass to {@link IdempotentConsumer#runOnce}. */
    public static UUID eventId(Headers headers) {
        Header header = headers.lastHeader(EVENT_ID);
        if (header == null) {
            throw new IllegalArgumentException("Kafka record has no " + EVENT_ID + " header");
        }
        return UUID.fromString(new String(header.value(), StandardCharsets.UTF_8));
    }
}
