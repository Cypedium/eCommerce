package se.aurellgoods.order.order;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import se.aurellgoods.order.catalog.Money;

/** The Order schema of libs/contracts/openapi/order-service.v1.yaml. Absent optional fields are left out. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record OrderView(String id, String number, String customerId, String customerEmail, OrderStatus status,
        Instant createdAt, Instant updatedAt, List<Line> lines, Money total, Address shippingAddress,
        String trackingNumber, String trackingUrl, List<HistoryEntry> history) {

    public record Line(String productId, String name, int quantity, Money unitPrice) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Address(String fullName, String street, String postalCode, String city, String country, String email,
            String phone) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record HistoryEntry(OrderStatus status, Instant at, String detail) {
    }

    public static OrderView of(Order order) {
        ShippingAddress address = order.getShippingAddress();
        return new OrderView(order.getId().toString(), order.getNumber(), order.getCustomerId(), order.getCustomerEmail(),
                order.getStatus(), order.getCreatedAt(), order.getUpdatedAt(),
                order.getLines().stream().map(line -> new Line(line.getProductId(), line.getName(), line.getQuantity(),
                        new Money(line.getUnitAmount(), order.getCurrency()))).toList(),
                new Money(order.getTotalAmount(), order.getCurrency()),
                new Address(address.getFullName(), address.getStreet(), address.getPostalCode(), address.getCity(),
                        address.getCountry(), address.getEmail(), address.getPhone()),
                order.getTrackingNumber(), order.getTrackingUrl(),
                order.getHistory().stream().map(change -> new HistoryEntry(change.getStatus(), change.getAt(),
                        change.getDetail())).toList());
    }
}
