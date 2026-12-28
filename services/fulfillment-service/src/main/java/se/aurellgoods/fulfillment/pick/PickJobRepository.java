package se.aurellgoods.fulfillment.pick;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface PickJobRepository extends JpaRepository<PickJob, UUID> {

    Optional<PickJob> findByOrderId(UUID orderId);

    boolean existsByOrderId(UUID orderId);

    List<PickJob> findByStatusInOrderByCreatedAtAsc(Collection<PickJobStatus> statuses, Limit limit);

    /** Serializes claims and packs of one job across pods. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from PickJob j where j.id = :id")
    Optional<PickJob> lockById(UUID id);

    /** Serializes the label results of one order across pods. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from PickJob j where j.orderId = :orderId")
    Optional<PickJob> lockByOrderId(UUID orderId);
}
