package se.aurellgoods.inventory.reservation;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ReservationRepository extends JpaRepository<Reservation, UUID> {

    Optional<Reservation> findByOrderId(String orderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Reservation r where r.orderId = :orderId")
    Optional<Reservation> lockByOrderId(@Param("orderId") String orderId);

    /**
     * Claims the reservation that expired first; SKIP LOCKED lets several pods run the expiry job at once without blocking or
     * releasing the same reservation twice.
     */
    @Query(value = """
            select * from reservation
            where status = 'RESERVED' and expires_at < :now
            order by expires_at limit 1
            for update skip locked
            """, nativeQuery = true)
    Optional<Reservation> claimExpired(@Param("now") Instant now);
}
