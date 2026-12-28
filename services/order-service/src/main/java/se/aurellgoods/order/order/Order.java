package se.aurellgoods.order.order;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "orders")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Order {

    @Id
    private UUID id;

    private String number;

    @Column(name = "customer_id")
    private String customerId;

    @Column(name = "customer_email")
    private String customerEmail;

    @Enumerated(EnumType.STRING)
    private OrderStatus status;

    @Column(name = "total_amount")
    private long totalAmount;

    private String currency;

    @Embedded
    private ShippingAddress shippingAddress;

    @Column(name = "return_url")
    private String returnUrl;

    @Column(name = "tracking_number")
    private String trackingNumber;

    @Column(name = "tracking_url")
    private String trackingUrl;

    @Column(name = "payment_authorized_at")
    private Instant paymentAuthorizedAt;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @ElementCollection
    @CollectionTable(name = "order_line", joinColumns = @JoinColumn(name = "order_id"))
    @OrderColumn(name = "line_no")
    private List<OrderLine> lines = new ArrayList<>();

    @ElementCollection
    @CollectionTable(name = "order_history", joinColumns = @JoinColumn(name = "order_id"))
    @OrderColumn(name = "seq")
    private List<StatusChange> history = new ArrayList<>();

    /** A checked-out order: placed, and its stock already reserved over gRPC. */
    public static Order placed(UUID id, String number, String customerId, String customerEmail, List<OrderLine> lines,
            String currency, ShippingAddress shippingAddress, String returnUrl, Instant now) {
        Order order = new Order();
        order.id = id;
        order.number = number;
        order.customerId = customerId;
        order.customerEmail = customerEmail;
        order.lines.addAll(lines);
        order.totalAmount = lines.stream().mapToLong(line -> Math.multiplyExact(line.getUnitAmount(), line.getQuantity())).sum();
        order.currency = currency;
        order.shippingAddress = shippingAddress;
        order.returnUrl = returnUrl;
        order.createdAt = now;
        order.status = OrderStatus.PLACED;
        order.history.add(new StatusChange(OrderStatus.PLACED, now, null));
        order.moveTo(OrderStatus.STOCK_RESERVED, null, now);
        return order;
    }

    /** Moves the saga on. Returns false, changing nothing, if the step is stale or a duplicate. */
    public boolean moveTo(OrderStatus next, String detail, Instant now) {
        if (!status.canMoveTo(next)) {
            return false;
        }
        status = next;
        updatedAt = now;
        history.add(new StatusChange(next, now, detail));
        return true;
    }

    /** The shopper approved the payment: the order no longer times out. Returns false if that is known or too late. */
    public boolean paymentAuthorized(Instant now) {
        if (paymentAuthorizedAt != null || !OrderStatus.AWAITING_PAYMENT.contains(status)) {
            return false;
        }
        paymentAuthorizedAt = now;
        return true;
    }

    public void ship(String trackingNumber, String trackingUrl) {
        this.trackingNumber = trackingNumber;
        this.trackingUrl = trackingUrl;
    }
}
