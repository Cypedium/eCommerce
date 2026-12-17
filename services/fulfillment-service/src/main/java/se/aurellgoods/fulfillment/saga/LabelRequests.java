package se.aurellgoods.fulfillment.saga;

import java.util.List;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.annotation.JsonInclude;

import se.aurellgoods.fulfillment.messaging.WorkPublisher;
import se.aurellgoods.fulfillment.messaging.WorkQueues;
import se.aurellgoods.fulfillment.pick.PickJob;
import se.aurellgoods.fulfillment.pick.PickJobRepository;
import se.aurellgoods.fulfillment.pick.PickJobStatus;
import se.aurellgoods.fulfillment.pick.ShippingAddress;

/** Builds label.request (libs/contracts/amqp/label.request.v1.schema.json) from a packed job. Personal data: not logged. */
@Slf4j
@Component
@RequiredArgsConstructor
public class LabelRequests {

    public static final String CARRIER = "PostNord";

    private final PickJobRepository jobs;
    private final WorkPublisher publisher;

    public record LabelRequest(String orderId, String orderNumber, String carrier, ShipTo shipTo, List<Line> lines) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ShipTo(String fullName, String street, String postalCode, String city, String country, String email,
            String phone) {
    }

    public record Line(String sku, String name, int quantity) {
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void request(UUID orderId) {
        PickJob job = jobs.findByOrderId(orderId).orElse(null);
        if (job == null || job.getStatus() != PickJobStatus.PACKED) {
            log.warn("No packed pick job for order {}; no label requested", orderId);
            return;
        }
        ShippingAddress address = job.getShippingAddress();
        LabelRequest request = new LabelRequest(orderId.toString(), job.getOrderNumber(), CARRIER,
                new ShipTo(address.getFullName(), address.getStreet(), address.getPostalCode(), address.getCity(),
                        address.getCountry(), address.getEmail(), address.getPhone()),
                job.getLines().stream().map(line -> new Line(line.getSku(), line.getName(), line.getQuantity())).toList());
        publisher.send(WorkQueues.LABEL_REQUEST, orderId.toString(), request, WorkQueues.LABEL_RESULT);
        log.info("Label requested for order {}", orderId);
    }
}
