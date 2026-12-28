package se.aurellgoods.inventory.reservation;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "reservation")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Reservation {

    @Id
    private UUID id;

    @Column(name = "order_id")
    private String orderId;

    @Enumerated(EnumType.STRING)
    private ReservationStatus status;

    /** Null once the payment is authorized: the units are held until it is captured or fails. */
    @Column(name = "expires_at")
    private Instant expiresAt;

    private String reason;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @ElementCollection
    @CollectionTable(name = "reservation_line", joinColumns = @JoinColumn(name = "reservation_id"))
    @OrderBy("productId")
    private List<ReservationLine> lines = new ArrayList<>();

    @ElementCollection
    @CollectionTable(name = "reservation_shortage", joinColumns = @JoinColumn(name = "reservation_id"))
    @OrderBy("productId")
    private List<Shortage> shortages = new ArrayList<>();

    static Reservation reserved(String orderId, Map<String, Integer> lines, Instant now, Instant expiresAt) {
        Reservation reservation = create(orderId, lines, ReservationStatus.RESERVED, now);
        reservation.expiresAt = expiresAt;
        return reservation;
    }

    static Reservation failed(String orderId, Map<String, Integer> lines, List<Shortage> shortages, Instant now) {
        Reservation reservation = create(orderId, lines, ReservationStatus.FAILED, now);
        reservation.shortages.addAll(shortages);
        return reservation;
    }

    private static Reservation create(String orderId, Map<String, Integer> lines, ReservationStatus status, Instant now) {
        Reservation reservation = new Reservation();
        reservation.id = UUID.randomUUID();
        reservation.orderId = orderId;
        reservation.status = status;
        reservation.createdAt = now;
        reservation.updatedAt = now;
        lines.forEach((productId, quantity) -> reservation.lines.add(new ReservationLine(productId, quantity)));
        return reservation;
    }

    /** Lines as productId -> quantity, in product-ID order (the stock lock order). */
    public Map<String, Integer> lineMap() {
        Map<String, Integer> map = new LinkedHashMap<>();
        lines.stream()
                .sorted(java.util.Comparator.comparing(ReservationLine::getProductId))
                .forEach(line -> map.put(line.getProductId(), line.getQuantity()));
        return map;
    }

    boolean isActive() {
        return status == ReservationStatus.RESERVED;
    }

    /** A reservation held for an authorized payment stays without a deadline. */
    void renew(Instant expiresAt, Instant now) {
        if (this.expiresAt != null) {
            this.expiresAt = expiresAt;
            this.updatedAt = now;
        }
    }

    void holdUntilPaid(Instant now) {
        this.expiresAt = null;
        this.updatedAt = now;
    }

    void moveTo(ReservationStatus next, String reason, Instant now) {
        this.status = next;
        this.reason = reason;
        this.updatedAt = now;
    }
}
