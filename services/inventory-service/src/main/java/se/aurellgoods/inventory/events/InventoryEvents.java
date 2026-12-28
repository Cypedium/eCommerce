package se.aurellgoods.inventory.events;

import java.util.List;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Component;

import se.aurellgoods.inventory.reservation.Reservation;
import se.aurellgoods.inventory.stock.Stock;
import se.aurellgoods.platform.messaging.Outbox;

/**
 * Inventory's Kafka facts, written to the platform outbox in the caller's transaction.
 * Payloads follow libs/contracts/events/inventory.*.v1.schema.json.
 */
@Component
@RequiredArgsConstructor
public class InventoryEvents {

    public static final String STOCK_CHANGED = "inventory.stock-changed";
    public static final String STOCK_RESERVED = "inventory.stock-reserved";
    public static final String RESERVATION_FAILED = "inventory.reservation-failed";

    private final Outbox outbox;

    record StockChanged(String productId, int available) {
    }

    record Line(String productId, int quantity) {
    }

    record StockReserved(String orderId, String reservationId, List<Line> lines, String expiresAt) {
    }

    record ShortageView(String productId, int requested, int available) {
    }

    record ReservationFailed(String orderId, String reason, List<ShortageView> shortages) {
    }

    /** The stock row's own time, not this pod's clock: it always increases, so the newest level wins in the catalog. */
    public void stockChanged(Stock stock) {
        outbox.publish(STOCK_CHANGED, stock.getProductId(), "StockChanged",
                new StockChanged(stock.getProductId(), Math.max(0, stock.available())), stock.getUpdatedAt());
    }

    public void stockReserved(Reservation reservation) {
        outbox.publish(STOCK_RESERVED, reservation.getOrderId(), "StockReserved", new StockReserved(
                reservation.getOrderId(), reservation.getId().toString(),
                reservation.getLines().stream().map(l -> new Line(l.getProductId(), l.getQuantity())).toList(),
                reservation.getExpiresAt().toString()));
    }

    public void reservationFailed(Reservation reservation) {
        outbox.publish(RESERVATION_FAILED, reservation.getOrderId(), "ReservationFailed", new ReservationFailed(
                reservation.getOrderId(), "INSUFFICIENT_STOCK",
                reservation.getShortages().stream()
                        .map(s -> new ShortageView(s.getProductId(), s.getRequested(), s.getAvailable())).toList()));
    }
}
