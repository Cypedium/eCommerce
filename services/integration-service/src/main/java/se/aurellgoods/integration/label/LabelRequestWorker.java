package se.aurellgoods.integration.label;

import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import se.aurellgoods.integration.IntegrationProperties;
import se.aurellgoods.integration.carrier.BookingRefusedException;
import se.aurellgoods.integration.carrier.LabelBooker;
import se.aurellgoods.integration.carrier.LabelBooker.Label;
import se.aurellgoods.integration.carrier.NotBookedException;
import se.aurellgoods.integration.carrier.OutcomeUnknownException;
import se.aurellgoods.platform.work.PermanentFailure;
import se.aurellgoods.platform.work.WorkPublisher;
import se.aurellgoods.platform.work.WorkRunner;

/**
 * Consumes label.request: books one label per order and answers on the reply-to queue. A booking that certainly failed
 * is retried by {@link WorkRunner}. One whose outcome is unknown is not: a person has to check with the carrier first.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LabelRequestWorker {

    static final String CARRIER = "PostNord";
    static final int MAX_TRACKING = 64;
    static final int MAX_URL = 2000;

    private final WorkRunner runner;
    private final WorkPublisher publisher;
    private final LabelBookings bookings;
    private final LabelBooker booker;
    private final IntegrationProperties properties;
    private final JsonMapper jsonMapper;
    private final Clock clock;

    /** Only what is checked here; the body goes to the carrier as it is. Never logged: the address is personal data. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record LabelRequest(String orderId, String carrier, JsonNode shipTo, List<JsonNode> lines) {
    }

    /** libs/contracts/amqp/label.result.v1.schema.json */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record LabelResult(String orderId, String carrier, String trackingNumber, String trackingUrl,
            String labelUrl) {
    }

    @RabbitListener(queues = LabelQueues.REQUEST)
    public void onLabelRequest(Message message) {
        runner.run(message, this::bookLabel);
    }

    private void bookLabel(Message message) {
        UUID orderId = orderId(message);
        Optional<LabelBooking> existing = bookings.start(orderId, CARRIER);
        LabelBooking booking = existing.isPresent() ? finished(existing.get()) : ask(orderId, message.getBody());
        answer(message, booking);
    }

    /** An earlier request for the order: its label if there is one. */
    private LabelBooking finished(LabelBooking booking) {
        if (booking.getStatus() == BookingStatus.BOOKED) {
            log.info("Order {} already has a label; sending the result again", booking.getOrderId());
            return booking;
        }
        if (booking.getStatus() == BookingStatus.BOOKING
                && clock.instant().isBefore(booking.getStartedAt().plus(properties.bookingWindow()))) {
            throw new IllegalStateException("another worker is booking this label");
        }
        // Still BOOKING after the window: the service died while the carrier was being asked.
        throw unknown(booking.getOrderId(), "an earlier attempt has no known outcome");
    }

    private LabelBooking ask(UUID orderId, byte[] request) {
        Label label;
        try {
            label = usable(booker.book(request));
        } catch (NotBookedException e) {
            bookings.nothingBooked(orderId);
            log.warn("No label for order {} yet: {}", orderId, e.getMessage());
            throw e;
        } catch (BookingRefusedException e) {
            bookings.nothingBooked(orderId);
            throw new PermanentFailure(e.getMessage());
        } catch (OutcomeUnknownException e) {
            throw unknown(orderId, e.getMessage());
        } catch (RuntimeException e) {
            throw unknown(orderId, e.getClass().getSimpleName());
        }
        // Logged before it is stored, so the number can be found if storing fails.
        log.info("Booked {} label {} for order {}", CARRIER, label.trackingNumber(), orderId);
        return bookings.booked(orderId, label);
    }

    private PermanentFailure unknown(UUID orderId, String why) {
        bookings.outcomeUnknown(orderId);
        log.error("Order {} may or may not have a {} label ({}). Check with the carrier before booking again", orderId,
                CARRIER, why);
        return new PermanentFailure("the booking's outcome is unknown");
    }

    private void answer(Message message, LabelBooking booking) {
        String orderId = booking.getOrderId().toString();
        String replyTo = message.getMessageProperties().getReplyTo();
        publisher.send(replyTo == null ? LabelQueues.RESULT : replyTo, orderId,
                new LabelResult(orderId, booking.getCarrier(), booking.getTrackingNumber(), booking.getTrackingUrl(),
                        booking.getLabelUrl()), null);
    }

    private UUID orderId(Message message) {
        LabelRequest request;
        UUID orderId;
        try {
            request = jsonMapper.readValue(message.getBody(), LabelRequest.class);
            orderId = UUID.fromString(request.orderId());
        } catch (RuntimeException e) {
            throw new PermanentFailure("malformed label.request message (" + e.getClass().getSimpleName() + ")");
        }
        if (!CARRIER.equals(request.carrier()) || request.shipTo() == null || !request.shipTo().isObject()
                || request.lines() == null || request.lines().isEmpty()) {
            throw new PermanentFailure("label.request violates its contract");
        }
        return orderId;
    }

    /** A label without a tracking number is of no use, but it may exist. Links that cannot be used are dropped. */
    private static Label usable(Label label) {
        String number = label.trackingNumber();
        if (number == null || number.isBlank() || number.length() > MAX_TRACKING) {
            throw new OutcomeUnknownException("the carrier's answer has no usable tracking number");
        }
        return new Label(number, https(label.trackingUrl()), https(label.labelUrl()));
    }

    private static String https(String url) {
        if (url == null || url.length() > MAX_URL) {
            return null;
        }
        try {
            URI uri = URI.create(url);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null ? url : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
