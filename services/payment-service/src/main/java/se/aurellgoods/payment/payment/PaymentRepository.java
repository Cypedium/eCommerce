package se.aurellgoods.payment.payment;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface PaymentRepository extends JpaRepository<Payment, UUID> {

    Optional<Payment> findByOrderId(UUID orderId);

    Optional<Payment> findByOrderIdAndCustomerId(UUID orderId, String customerId);

    Optional<Payment> findByProviderSessionId(String providerSessionId);

    /** The payment, locked for this transaction; empty if unknown or another pod is working on it. */
    @Query(value = "select * from payment where id = :id for update skip locked", nativeQuery = true)
    Optional<Payment> lockById(UUID id);

    /**
     * Every payment that can still move, or whose unused authorization must be cancelled, oldest first. No limit: the oldest ones stay open for up to 14 minutes, so a
     * limited list would hide newer payments behind them.
     */
    @Query(value = """
            select id from payment
            where status in ('PENDING', 'AWAITING_SHOPPER', 'AUTHORIZED') or authorization_token is not null
            order by created_at""", nativeQuery = true)
    List<UUID> findOpen();

    @Modifying
    @Query(value = "insert into reserved_order (order_id, reserved_at) values (:orderId, :at) on conflict do nothing",
            nativeQuery = true)
    void markStockReserved(UUID orderId, Instant at);

    @Query(value = "select exists (select 1 from reserved_order where order_id = :orderId)", nativeQuery = true)
    boolean isStockReserved(UUID orderId);
}
