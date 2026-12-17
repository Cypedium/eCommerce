package se.aurellgoods.fulfillment.pick;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/** The PickJob schema of libs/contracts/openapi/fulfillment-service.v1.yaml. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PickJobView(String id, String orderId, String orderNumber, PickJobStatus status, Instant createdAt,
        String claimedBy, List<Line> lines, Address shippingAddress) {

    public record Line(String productId, String sku, String name, int quantity) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Address(String fullName, String street, String postalCode, String city, String country, String email,
            String phone) {
    }

    static PickJobView of(PickJob job) {
        ShippingAddress address = job.getShippingAddress();
        return new PickJobView(job.getId().toString(), job.getOrderId().toString(), job.getOrderNumber(),
                job.getStatus(), job.getCreatedAt(), job.getClaimedBy(),
                job.getLines().stream().map(line -> new Line(line.getProductId(), line.getSku(), line.getName(),
                        line.getQuantity())).toList(),
                new Address(address.getFullName(), address.getStreet(), address.getPostalCode(), address.getCity(),
                        address.getCountry(), address.getEmail(), address.getPhone()));
    }
}
