package se.aurellgoods.payment.payment;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import se.aurellgoods.payment.PaymentProperties;
import se.aurellgoods.payment.provider.PaymentProvider;
import se.aurellgoods.payment.provider.ProviderException;

/**
 * The payment's state machine. Every trigger (order.placed, inventory.stock-reserved, Klarna's callback, the
 * simulator page, the sweep job) calls {@link #advance}, which locks the payment and takes it as far as it can go:
 * <pre>PENDING → AWAITING_SHOPPER → AUTHORIZED → CAPTURED, or FAILED</pre>
 * Provider calls happen under the row lock, so two pods never capture twice; state and event commit together.
 * The authorization commits before the capture starts: whatever happens to the capture, the payment stays AUTHORIZED,
 * which never expires, and the capture is repeated with the same idempotency key. payment.authorized commits with it
 * and stops the other services' timers, so a slow capture does not get the order cancelled.
 * A provider that is unavailable leaves the payment where it is, and the sweep job tries again.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentProcessor {

    static final String CALLBACK_PATH = "/v1/webhooks/klarna/";

    private final PaymentRepository payments;
    private final PaymentProvider provider;
    private final PaymentEvents events;
    private final PaymentProperties properties;
    private final Clock clock;
    private final TransactionTemplate transaction;

    /**
     * Does nothing if the payment is unknown, final, or locked by another pod right now. Call it outside a transaction:
     * the authorization and the capture each need their own commit.
     */
    public void advance(UUID paymentId) {
        boolean authorized = Boolean.TRUE.equals(transaction.execute(status ->
                payments.lockById(paymentId).map(this::advanceToAuthorized).orElse(false)));
        if (authorized) {
            transaction.executeWithoutResult(status ->
                    payments.lockById(paymentId).ifPresent(this::captureWhenStockIsReserved));
        }
    }

    /** True if the payment is authorized, now or since before. */
    private boolean advanceToAuthorized(Payment payment) {
        try {
            if (payment.getStatus() == PaymentStatus.PENDING) {
                createSession(payment);
            }
            if (payment.getStatus() == PaymentStatus.AWAITING_SHOPPER) {
                checkShopper(payment);
            }
        } catch (ProviderException e) {
            if (e.isRetryable()) {
                log.info("Payment {} waits for the provider ({})", payment.getId(), e.getMessage());
                failIfExpired(payment);
            } else {
                log.error("Payment {} refused by the provider in {}: {}", payment.getId(), payment.getStatus(), e.getMessage());
                fail(payment, FailureReason.ERROR);
            }
        }
        return payment.getStatus() == PaymentStatus.AUTHORIZED;
    }

    private void createSession(Payment payment) {
        if (failIfExpired(payment)) {
            return;
        }
        PaymentProvider.Session session = provider.createSession(payment, statusCallback(payment));
        payment.awaitShopper(session.id(), session.redirectUrl(), now());
    }

    private void checkShopper(Payment payment) {
        PaymentProvider.SessionState state = provider.sessionState(payment.getProviderSessionId());
        switch (state.kind()) {
            case WAITING -> failIfExpired(payment);
            case FAILED -> fail(payment, state.reason());
            case APPROVED -> {
                // An approval after the deadline is not used: the order is being cancelled and its stock released.
                if (failIfExpired(payment)) {
                    return;
                }
                PaymentProvider.Authorization authorization = provider.authorize(state.authorizationToken(), payment);
                if (authorization.accepted()) {
                    payment.authorize(authorization.providerOrderId(), now());
                    events.authorized(payment);
                } else {
                    provider.cancel(authorization.providerOrderId());
                    fail(payment, FailureReason.REJECTED);
                }
            }
        }
    }

    private void captureWhenStockIsReserved(Payment payment) {
        if (payment.getStatus() != PaymentStatus.AUTHORIZED || !payments.isStockReserved(payment.getOrderId())) {
            return;
        }
        try {
            provider.capture(payment.getProviderOrderId(), payment.getAmount(), "capture-" + payment.getId());
        } catch (ProviderException e) {
            if (e.isRetryable()) {
                log.info("Payment {} waits for the provider ({})", payment.getId(), e.getMessage());
                return;
            }
            log.error("Capture of payment {} refused by the provider: {}", payment.getId(), e.getMessage());
            if (!settleRefusedCapture(payment)) {
                return;
            }
        }
        captured(payment);
    }

    /**
     * A refusal does not prove the money was not taken: an earlier attempt may have gone through without its answer
     * reaching us. True if the provider has captured the payment. If not, the payment fails; if the provider cannot
     * say, it stays AUTHORIZED and the sweep job tries again.
     */
    private boolean settleRefusedCapture(Payment payment) {
        boolean captured;
        try {
            captured = provider.isCaptured(payment.getProviderOrderId(), payment.getAmount());
        } catch (ProviderException e) {
            log.error("Payment {} may or may not be captured, the provider did not say: {}", payment.getId(), e.getMessage());
            return false;
        }
        if (!captured) {
            fail(payment, FailureReason.ERROR);
        }
        return captured;
    }

    private void captured(Payment payment) {
        payment.capture(now());
        events.captured(payment);
        log.info("Payment {} captured for order {}", payment.getId(), payment.getOrderId());
    }

    /**
     * Only a payment the shopper has not approved yet can expire; an authorized one is captured when stock allows. The
     * deadline counts from the order's placedAt, as order-service's saga timeout does, so a replayed or late order.placed
     * never opens a fresh payment window. It is a minute shorter than that timeout, so that payment.authorized arrives
     * before the order is cancelled.
     */
    private boolean failIfExpired(Payment payment) {
        boolean waiting = payment.getStatus() == PaymentStatus.PENDING
                || payment.getStatus() == PaymentStatus.AWAITING_SHOPPER;
        if (waiting && payment.getOrderPlacedAt().plus(properties.timeout()).isBefore(now())) {
            fail(payment, FailureReason.EXPIRED);
            return true;
        }
        return false;
    }

    private void fail(Payment payment, FailureReason reason) {
        if (payment.getStatus() == PaymentStatus.AUTHORIZED && payment.getProviderOrderId() != null) {
            try {
                provider.cancel(payment.getProviderOrderId());
            } catch (ProviderException e) {
                log.error("Payment {} failed but its authorization was not cancelled; cancel it at the provider",
                        payment.getId());
            }
        }
        payment.fail(reason, now());
        events.failed(payment);
        log.info("Payment {} failed for order {}: {}", payment.getId(), payment.getOrderId(), reason);
    }

    /** Klarna's status callback: the payment ID plus a secret only this payment's URL carries. */
    URI statusCallback(Payment payment) {
        return UriComponentsBuilder.fromUri(properties.publicBaseUrl()).path(CALLBACK_PATH + payment.getId())
                .queryParam("token", payment.getCallbackToken()).build().toUri();
    }

    private Instant now() {
        return clock.instant();
    }
}
