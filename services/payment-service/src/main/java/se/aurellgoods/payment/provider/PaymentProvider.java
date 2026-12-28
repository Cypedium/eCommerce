package se.aurellgoods.payment.provider;

import java.net.URI;

import se.aurellgoods.payment.payment.FailureReason;
import se.aurellgoods.payment.payment.Payment;

/**
 * A payment provider's hosted payment flow. Card data stays with the provider (PCI DSS SAQ A).
 * Implementations: Klarna (test mode) and a local simulator. Calls throw {@link ProviderException}.
 */
public interface PaymentProvider {

    /** Creates the hosted payment page. {@code statusCallback} is where the provider reports changes. */
    Session createSession(Payment payment, URI statusCallback);

    /** The session's real state, asked from the provider (never taken from a callback's body). */
    SessionState sessionState(String sessionId);

    /**
     * Turns the shopper's approval into an authorized order at the provider. Repeating it with the same token returns the
     * same order.
     */
    Authorization authorize(String authorizationToken, Payment payment);

    /** Takes the money. {@code idempotencyKey} makes a repeated call harmless. */
    void capture(String providerOrderId, long amount, String idempotencyKey);

    /** Whether the provider has already taken this amount, for a capture whose outcome we do not know. */
    boolean isCaptured(String providerOrderId, long amount);

    /** Gives up an authorization that will not be captured. */
    void cancel(String providerOrderId);

    record Session(String id, URI redirectUrl) {
    }

    /** WAITING: the shopper is not done. APPROVED carries the authorization token; FAILED the reason. */
    record SessionState(Kind kind, String authorizationToken, FailureReason reason) {

        public enum Kind { WAITING, APPROVED, FAILED }

        public static SessionState waiting() {
            return new SessionState(Kind.WAITING, null, null);
        }

        public static SessionState approved(String authorizationToken) {
            return new SessionState(Kind.APPROVED, authorizationToken, null);
        }

        public static SessionState failed(FailureReason reason) {
            return new SessionState(Kind.FAILED, null, reason);
        }
    }

    /** {@code accepted} false: the provider's fraud check said no; the order, if any, must be cancelled. */
    record Authorization(String providerOrderId, boolean accepted) {
    }
}
