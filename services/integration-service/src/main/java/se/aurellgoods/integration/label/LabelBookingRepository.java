package se.aurellgoods.integration.label;

import java.time.Instant;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LabelBookingRepository extends JpaRepository<LabelBooking, UUID> {

    /** 1 if the order had no booking and now has one in progress, otherwise 0. */
    @Modifying
    @Query(value = """
            insert into label_booking (order_id, status, carrier, started_at)
            values (:orderId, 'BOOKING', :carrier, :now)
            on conflict (order_id) do nothing
            """, nativeQuery = true)
    int startIfAbsent(@Param("orderId") UUID orderId, @Param("carrier") String carrier, @Param("now") Instant now);
}
