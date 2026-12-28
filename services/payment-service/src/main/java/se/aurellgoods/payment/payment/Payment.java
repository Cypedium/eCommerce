package se.aurellgoods.payment.payment;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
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
@Table(name = "payment")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Payment {

    @Id
    private UUID id;

    @Column(name = "order_id")
    private UUID orderId;

    @Column(name = "order_number")
    private String orderNumber;

    @Column(name = "customer_id")
    private String customerId;

    private long amount;

    private String currency;

    @Column(name = "return_url")
    private String returnUrl;

    @Enumerated(EnumType.STRING)
    private PaymentStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "failure_reason")
    private FailureReason failureReason;

    private String provider;

    @Column(name = "provider_session_id")
    private String providerSessionId;

    @Column(name = "redirect_url")
    private String redirectUrl;

    @Column(name = "provider_order_id")
    private String providerOrderId;

    /** Set while we do not know, or have not undone, what the provider made of the shopper's approval. */
    @Column(name = "authorization_token")
    private String authorizationToken;

    @Column(name = "callback_token")
    private String callbackToken;

    @Column(name = "order_placed_at")
    private Instant orderPlacedAt;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @Column(name = "captured_at")
    private Instant capturedAt;

    @ElementCollection
    @CollectionTable(name = "payment_line", joinColumns = @JoinColumn(name = "payment_id"))
    @OrderColumn(name = "line_no")
    private List<PaymentLine> lines = new ArrayList<>();

    public static Payment pending(UUID id, UUID orderId, String orderNumber, String customerId, List<PaymentLine> lines,
            String currency, String returnUrl, Instant orderPlacedAt, String provider, String callbackToken, Instant now) {
        Payment payment = new Payment();
        payment.id = id;
        payment.orderId = orderId;
        payment.orderNumber = orderNumber;
        payment.customerId = customerId;
        payment.lines.addAll(lines);
        payment.amount = lines.stream().mapToLong(PaymentLine::total).sum();
        payment.currency = currency;
        payment.returnUrl = returnUrl;
        payment.status = PaymentStatus.PENDING;
        payment.provider = provider;
        payment.callbackToken = callbackToken;
        payment.orderPlacedAt = orderPlacedAt;
        payment.createdAt = now;
        payment.updatedAt = now;
        return payment;
    }

    void awaitShopper(String sessionId, URI redirectUrl, Instant now) {
        providerSessionId = sessionId;
        this.redirectUrl = redirectUrl.toString();
        move(PaymentStatus.AWAITING_SHOPPER, now);
    }

    void approve(String authorizationToken, Instant now) {
        this.authorizationToken = authorizationToken;
        updatedAt = now;
    }

    boolean hasUnsettledAuthorization() {
        return authorizationToken != null;
    }

    /** The provider's order behind a failed payment's approval, still to be cancelled. */
    void foundUnusedOrder(String providerOrderId) {
        this.providerOrderId = providerOrderId;
    }

    void settleAuthorization() {
        authorizationToken = null;
    }

    void authorize(String providerOrderId, Instant now) {
        this.providerOrderId = providerOrderId;
        settleAuthorization();
        move(PaymentStatus.AUTHORIZED, now);
    }

    void capture(Instant now) {
        capturedAt = now;
        move(PaymentStatus.CAPTURED, now);
    }

    void fail(FailureReason reason, Instant now) {
        failureReason = reason;
        move(PaymentStatus.FAILED, now);
    }

    private void move(PaymentStatus next, Instant now) {
        if (status.isFinal()) {
            throw new IllegalStateException("Payment " + id + " is already " + status);
        }
        status = next;
        updatedAt = now;
    }
}
