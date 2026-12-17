package se.aurellgoods.inventory.reservation;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Releases reservations whose payment was not captured within the TTL (INV-1). Safe to run on every pod. */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReservationExpiryJob {

    static final int BATCH_SIZE = 100;

    private final ReservationService reservations;

    @Scheduled(fixedDelayString = "${inventory.expiry-interval:30s}", initialDelayString = "${inventory.expiry-interval:30s}")
    public void releaseExpired() {
        try {
            int released;
            do {
                released = reservations.expireDue(BATCH_SIZE);
                if (released > 0) {
                    log.info("Released {} expired reservations", released);
                }
            } while (released == BATCH_SIZE);
        } catch (RuntimeException e) {
            log.warn("Reservation expiry run failed; retrying next interval", e);
        }
    }
}
