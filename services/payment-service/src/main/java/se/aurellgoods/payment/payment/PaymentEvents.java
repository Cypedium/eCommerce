package se.aurellgoods.payment.payment;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Component;

import se.aurellgoods.platform.messaging.Outbox;

/** payment-service's Kafka facts, in the caller's transaction (libs/contracts/events/payment.*.v1.schema.json). */
@Component
@RequiredArgsConstructor
public class PaymentEvents {

    public static final String CAPTURED = "payment.captured";
    public static final String FAILED = "payment.failed";

    private final Outbox outbox;

    record Money(long amount, String currency) {
    }

    record PaymentCaptured(String orderId, String paymentId, Money amount, String capturedAt) {
    }

    record PaymentFailed(String orderId, String paymentId, FailureReason reason) {
    }

    void captured(Payment payment) {
        outbox.publish(CAPTURED, payment.getOrderId().toString(), "PaymentCaptured", new PaymentCaptured(
                payment.getOrderId().toString(), payment.getId().toString(),
                new Money(payment.getAmount(), payment.getCurrency()), payment.getCapturedAt().toString()));
    }

    void failed(Payment payment) {
        outbox.publish(FAILED, payment.getOrderId().toString(), "PaymentFailed", new PaymentFailed(
                payment.getOrderId().toString(), payment.getId().toString(), payment.getFailureReason()));
    }
}
