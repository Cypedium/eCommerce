package se.aurellgoods.payment.simulator;

import java.net.URI;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import se.aurellgoods.payment.PaymentProperties;
import se.aurellgoods.payment.payment.FailureReason;
import se.aurellgoods.payment.payment.Payment;
import se.aurellgoods.payment.provider.PaymentProvider;

/**
 * Local stand-in for Klarna when there are no Playground credentials: its "hosted page" is
 * {@link SimulatorController}'s approve/decline form. Decisions are kept in memory, so it is for one local instance.
 */
public class SimulatorProvider implements PaymentProvider {

    static final String PAGE_PATH = "/v1/test-payments/";

    private final PaymentProperties properties;
    private final Map<String, Boolean> decisions = new ConcurrentHashMap<>();

    public SimulatorProvider(PaymentProperties properties) {
        this.properties = properties;
    }

    @Override
    public Session createSession(Payment payment, URI statusCallback) {
        String sessionId = "sim-" + UUID.randomUUID(); // unguessable: it is the page's only protection
        return new Session(sessionId, URI.create(properties.publicBaseUrl() + PAGE_PATH + sessionId));
    }

    void decide(String sessionId, boolean approved) {
        decisions.putIfAbsent(sessionId, approved);
    }

    @Override
    public SessionState sessionState(String sessionId) {
        Boolean approved = decisions.get(sessionId);
        if (approved == null) {
            return SessionState.waiting();
        }
        return approved ? SessionState.approved("auth-" + sessionId) : SessionState.failed(FailureReason.DECLINED);
    }

    @Override
    public Authorization authorize(String authorizationToken, Payment payment) {
        return new Authorization("sim-order-" + UUID.randomUUID(), true);
    }

    @Override
    public void capture(String providerOrderId, long amount, String idempotencyKey) {
        // Nothing moves: test mode.
    }

    @Override
    public boolean isCaptured(String providerOrderId, long amount) {
        return false; // Never asked: the simulator refuses no capture.
    }

    @Override
    public void cancel(String providerOrderId) {
        // Nothing to give back: test mode.
    }
}
