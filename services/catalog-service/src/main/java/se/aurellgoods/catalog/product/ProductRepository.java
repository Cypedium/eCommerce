package se.aurellgoods.catalog.product;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ProductRepository extends JpaRepository<Product, String> {

    @Query("select p from Product p order by p.createdAt, p.id")
    List<Product> findPage(Limit limit);

    @Query("select p from Product p join p.categories c where c.slug = :categorySlug order by p.createdAt, p.id")
    List<Product> findPageByCategory(@Param("categorySlug") String categorySlug, Limit limit);

    /** The page after a cursor. The row comparison uses the (created_at, id) index. */
    @Query(value = """
            select p.* from product p
            where (p.created_at, p.id) > (:createdAt, :id)
            order by p.created_at, p.id
            limit :limit
            """, nativeQuery = true)
    List<Product> findPageAfter(@Param("createdAt") Instant createdAt, @Param("id") String id, @Param("limit") int limit);

    @Query(value = """
            select p.* from product p
            join product_category pc on pc.product_id = p.id
            join category c on c.id = pc.category_id
            where c.slug = :categorySlug and (p.created_at, p.id) > (:createdAt, :id)
            order by p.created_at, p.id
            limit :limit
            """, nativeQuery = true)
    List<Product> findPageByCategoryAfter(@Param("categorySlug") String categorySlug, @Param("createdAt") Instant createdAt,
            @Param("id") String id, @Param("limit") int limit);

    Optional<Product> findBySlug(String slug);

    boolean existsBySlug(String slug);

    boolean existsBySku(String sku);

    boolean existsBySlugAndIdNot(String slug, String id);

    boolean existsBySkuAndIdNot(String sku, String id);

    @Query(value = "select nextval('product_number_seq')", nativeQuery = true)
    long nextProductNumber();

    /**
     * Applies an absolute stock level unless a newer one was already applied, so a late or replayed event
     * can never move the stock backwards.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            update product set stock_available = :available, stock_updated_at = :occurredAt
            where id = :id and (stock_updated_at is null or stock_updated_at < :occurredAt)
            """, nativeQuery = true)
    int updateStock(@Param("id") String id, @Param("available") int available, @Param("occurredAt") Instant occurredAt);
}
