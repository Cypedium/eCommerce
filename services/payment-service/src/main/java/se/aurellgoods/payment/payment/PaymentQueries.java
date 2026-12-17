package se.aurellgoods.payment.payment;

import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads: the shopper's own payment, and the check behind Klarna's callback. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PaymentQueries {

    private final PaymentRepository payments;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PaymentView(String orderId, PaymentStatus status, Money amount, FailureReason failureReason,
            NextAction nextAction) {
    }

    public record Money(long amount, String currency) {
    }

    public record NextAction(String type, String url) {
    }

    /** Someone else's payment looks exactly like a missing one. */
    public Optional<PaymentView> customerPayment(String customerId, UUID orderId) {
        return payments.findByOrderIdAndCustomerId(orderId, customerId).map(payment -> new PaymentView(
                payment.getOrderId().toString(), payment.getStatus(),
                new Money(payment.getAmount(), payment.getCurrency()), payment.getFailureReason(),
                payment.getStatus() == PaymentStatus.AWAITING_SHOPPER
                        ? new NextAction("redirect", payment.getRedirectUrl()) : null));
    }

    /** Constant-time comparison, so the token cannot be guessed byte by byte. */
    public boolean callbackTokenMatches(UUID paymentId, String token) {
        return token != null && payments.findById(paymentId)
                .map(payment -> MessageDigest.isEqual(payment.getCallbackToken().getBytes(StandardCharsets.UTF_8),
                        token.getBytes(StandardCharsets.UTF_8)))
                .orElse(false);
    }

    public Optional<Payment> bySession(String sessionId) {
        return payments.findByProviderSessionId(sessionId);
    }
}
