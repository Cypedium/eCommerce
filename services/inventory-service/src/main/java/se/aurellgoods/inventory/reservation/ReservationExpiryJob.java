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

    private final ReservationService reservations;

    @Scheduled(fixedDelayString = "${inventory.expiry-interval:30s}", initialDelayString = "${inventory.expiry-interval:30s}")
    public void releaseExpired() {
        int released = 0;
        try {
            while (reservations.expireNext()) {
                released++;
            }
        } catch (RuntimeException e) {
            log.warn("Reservation expiry run failed; retrying next interval", e);
        }
        if (released > 0) {
            log.info("Released {} expired reservations", released);
        }
    }
}
