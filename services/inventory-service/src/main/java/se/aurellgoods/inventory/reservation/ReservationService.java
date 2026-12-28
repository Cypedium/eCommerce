package se.aurellgoods.inventory.reservation;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import se.aurellgoods.inventory.InventoryProperties;
import se.aurellgoods.inventory.events.InventoryEvents;
import se.aurellgoods.inventory.stock.Stock;
import se.aurellgoods.inventory.stock.StockService;

/**
 * Reservations for the checkout saga (CLAUDE.md §6). Lock order everywhere: the reservation row (if any), then
 * stock rows in product-ID order.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReservationService {

    private final ReservationRepository reservations;
    private final StockService stock;
    private final InventoryEvents events;
    private final InventoryProperties properties;
    private final Clock clock;

    /**
     * Reserves every line or none. Idempotent by order ID. A retry locks the reservation first and the stock never,
     * the same order as release, commit and expiry use. A concurrent first call waits for the stock rows instead, and
     * then sees the other call's result.
     */
    @Transactional
    public ReserveOutcome reserve(String orderId, SortedMap<String, Integer> lines) {
        Optional<Reservation> earlier = reservations.lockByOrderId(orderId);
        if (earlier.isPresent()) {
            return repeat(earlier.get(), lines);
        }
        Map<String, Stock> locked = stock.lock(lines);
        Optional<Reservation> concurrent = reservations.findByOrderId(orderId);
        if (concurrent.isPresent()) {
            return ReserveOutcome.of(concurrent.get(), lines);
        }
        Instant now = clock.instant();
        List<Shortage> shortages = lines.entrySet().stream()
                .filter(line -> available(locked.get(line.getKey())) < line.getValue())
                .map(line -> new Shortage(line.getKey(), line.getValue(), available(locked.get(line.getKey()))))
                .toList();
        if (!shortages.isEmpty()) {
            Reservation failed = reservations.save(Reservation.failed(orderId, lines, shortages, now));
            events.reservationFailed(failed);
            return ReserveOutcome.of(failed, lines);
        }
        stock.reserve(locked, lines);
        Reservation reserved = reservations.save(
                Reservation.reserved(orderId, lines, now, now.plus(properties.reservationTtl())));
        events.stockReserved(reserved);
        return ReserveOutcome.of(reserved, lines);
    }

    /** The order is only created after this answer, so an active hold gets its full time again to be paid in. */
    private ReserveOutcome repeat(Reservation reservation, SortedMap<String, Integer> lines) {
        if (reservation.isActive() && reservation.lineMap().equals(lines)) {
            Instant now = clock.instant();
            reservation.renew(now.plus(properties.reservationTtl()), now);
        }
        return ReserveOutcome.of(reservation, lines);
    }

    /** The stored answer for an order, e.g. after losing a race on the order ID's unique constraint. */
    @Transactional(readOnly = true)
    public Optional<ReserveOutcome> outcomeFor(String orderId, SortedMap<String, Integer> lines) {
        return reservations.findByOrderId(orderId).map(reservation -> ReserveOutcome.of(reservation, lines));
    }

    /** Releases an active reservation. Returns false if the order has none. */
    @Transactional
    public boolean release(String orderId, String reason) {
        return reservations.lockByOrderId(orderId)
                .filter(reservation -> reservation.getStatus() == ReservationStatus.RESERVED)
                .map(reservation -> {
                    releaseLocked(reservation, ReservationStatus.RELEASED, reason);
                    return true;
                })
                .orElse(false);
    }

    /**
     * Payment authorized: the reservation no longer expires, however long the capture takes. payment-service always
     * ends the payment, which sells or releases the units. Ignored if the reservation has already ended.
     */
    @Transactional
    public void hold(String orderId) {
        Optional<Reservation> active = reservations.lockByOrderId(orderId).filter(Reservation::isActive);
        if (active.isEmpty()) {
            log.info("Order {} has no active reservation to hold; authorization ignored", orderId);
            return;
        }
        active.get().holdUntilPaid(clock.instant());
    }

    /**
     * Payment captured: the units are sold. If the reservation already expired, the units are taken from available
     * stock when possible; otherwise the order was oversold and needs an admin (logged as an error).
     */
    @Transactional
    public boolean commit(String orderId) {
        Optional<Reservation> found = reservations.lockByOrderId(orderId);
        if (found.isEmpty() || found.get().getStatus() == ReservationStatus.FAILED) {
            log.warn("Payment captured for order {} without a reservation; nothing to commit", orderId);
            return false;
        }
        Reservation reservation = found.get();
        Map<String, Integer> lines = reservation.getLines().isEmpty() ? Map.of() : new TreeMap<>(reservation.lineMap());
        Instant now = clock.instant();
        switch (reservation.getStatus()) {
            case COMMITTED -> {
                return true;
            }
            case RESERVED -> stock.commitReserved(stock.lock(new TreeMap<>(lines)), lines);
            default -> {
                if (!stock.takeAvailable(stock.lock(new TreeMap<>(lines)), lines)) {
                    log.error("Order {} was paid after its reservation was {} and the stock is gone; needs an admin",
                            orderId, reservation.getStatus());
                    return false;
                }
            }
        }
        reservation.moveTo(ReservationStatus.COMMITTED, null, now);
        return true;
    }

    /**
     * Releases the reservation that expired first. Returns false if there is none. One per transaction: a transaction
     * that released several would lock their stock rows out of product-ID order and could deadlock with a checkout.
     */
    @Transactional
    public boolean expireNext() {
        Optional<Reservation> expired = reservations.claimExpired(clock.instant());
        expired.ifPresent(reservation -> releaseLocked(reservation, ReservationStatus.EXPIRED, "expired"));
        return expired.isPresent();
    }

    private void releaseLocked(Reservation reservation, ReservationStatus to, String reason) {
        SortedMap<String, Integer> lines = new TreeMap<>(reservation.lineMap());
        stock.release(stock.lock(lines), lines);
        reservation.moveTo(to, reason, clock.instant());
    }

    private static int available(Stock stock) {
        return stock == null ? 0 : Math.max(0, stock.available());
    }
}
