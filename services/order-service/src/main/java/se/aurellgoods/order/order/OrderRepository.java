package se.aurellgoods.order.order;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface OrderRepository extends JpaRepository<Order, UUID>, JpaSpecificationExecutor<Order> {

    Optional<Order> findByIdAndCustomerId(UUID id, String customerId);

    List<Order> findByCustomerIdOrderByCreatedAtDesc(String customerId, Pageable page);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.id = :id")
    Optional<Order> lockById(UUID id);

    @Query(value = "select nextval('order_number_seq')", nativeQuery = true)
    long nextNumber();

    /** Orders waiting for the shopper to pay since before {@code cutoff}, so not authorized ones; rows other pods hold are skipped. */
    @Query(value = """
            select id from orders
            where status in ('PLACED', 'STOCK_RESERVED') and updated_at < :cutoff
                and payment_authorized_at is null
            order by updated_at
            limit :limit
            for update skip locked""", nativeQuery = true)
    List<UUID> claimTimedOut(Instant cutoff, int limit);

    static Specification<Order> hasStatus(OrderStatus status) {
        return status == null ? Specification.unrestricted() : (root, query, cb) -> cb.equal(root.get("status"), status);
    }

    static Specification<Order> createdFrom(Instant from) {
        return from == null ? Specification.unrestricted()
                : (root, query, cb) -> cb.greaterThanOrEqualTo(root.get("createdAt"), from);
    }

    static Specification<Order> createdBefore(Instant before) {
        return before == null ? Specification.unrestricted()
                : (root, query, cb) -> cb.lessThan(root.get("createdAt"), before);
    }
}
