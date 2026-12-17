package se.aurellgoods.payment.payment;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import se.aurellgoods.payment.PaymentProperties;

/** Records a payment for a placed order, once (order.placed may be delivered again). */
@Service
@RequiredArgsConstructor
public class PaymentCreator {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final PaymentRepository payments;
    private final PaymentProperties properties;
    private final Clock clock;

    /** Returns the payment's ID, new or existing. */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID create(UUID orderId, String orderNumber, String customerId, List<PaymentLine> lines, String currency,
            String returnUrl, Instant orderPlacedAt) {
        Optional<Payment> existing = payments.findByOrderId(orderId);
        if (existing.isPresent()) {
            return existing.get().getId();
        }
        Payment payment = Payment.pending(UUID.randomUUID(), orderId, orderNumber, customerId, lines, currency, returnUrl,
                orderPlacedAt, properties.provider(), newToken(), clock.instant());
        return payments.save(payment).getId();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void stockReserved(UUID orderId) {
        payments.markStockReserved(orderId, clock.instant());
    }

    private static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
