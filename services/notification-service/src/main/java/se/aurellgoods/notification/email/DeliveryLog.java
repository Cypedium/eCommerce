package se.aurellgoods.notification.email;

import java.time.Clock;
import java.util.UUID;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Which emails were sent, and the rule that an order gets each of them once. */
@Service
@RequiredArgsConstructor
public class DeliveryLog {

    private final EmailDeliveryRepository deliveries;
    private final Clock clock;

    /**
     * Runs {@code send} unless this email was already sent. The entry is written first, in the same transaction: a
     * second worker with the same email waits for it, and if sending fails the entry is rolled back. A crash after the
     * mail server accepted the email but before the commit sends it again, which is better than losing it (ADR 0013).
     *
     * @return false if the email was already sent
     */
    @Transactional
    public boolean sendOnce(UUID orderId, EmailType type, Runnable send) {
        if (deliveries.addIfAbsent(UUID.randomUUID(), orderId, type.name(), clock.instant()) == 0) {
            return false;
        }
        send.run();
        return true;
    }
}
