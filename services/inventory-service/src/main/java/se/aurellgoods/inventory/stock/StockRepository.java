package se.aurellgoods.inventory.stock;

import java.util.Collection;
import java.util.List;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface StockRepository extends JpaRepository<Stock, String> {

    /**
     * Locks the rows (SELECT ... FOR UPDATE) in product-ID order. Every writer locks in this order, so two checkouts
     * for overlapping products wait for each other instead of deadlocking, and the last unit goes to exactly one.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Stock s where s.productId in :ids order by s.productId")
    List<Stock> lockAll(@Param("ids") Collection<String> ids);

    /** Creates an empty stock row if the product has none, so it can be locked and set. */
    @Modifying
    @Query(value = "insert into stock (product_id, on_hand, reserved) values (:id, 0, 0) on conflict do nothing",
            nativeQuery = true)
    void ensureExists(@Param("id") String productId);
}
