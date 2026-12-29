package se.aurellgoods.notification.email;

import java.time.Instant;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EmailDeliveryRepository extends JpaRepository<EmailDelivery, UUID> {

    /**
     * Adds the log entry unless this order already has one of this type: 1 if added, 0 if not. While another
     * transaction is adding the same entry, this waits to see whether that one commits.
     */
    @Modifying
    @Query(value = """
            insert into email_delivery (id, order_id, type, sent_at) values (:id, :orderId, :type, :sentAt)
            on conflict (order_id, type) do nothing
            """, nativeQuery = true)
    int addIfAbsent(@Param("id") UUID id, @Param("orderId") UUID orderId, @Param("type") String type,
            @Param("sentAt") Instant sentAt);
}
