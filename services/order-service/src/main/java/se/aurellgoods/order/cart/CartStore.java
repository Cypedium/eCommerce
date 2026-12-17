package se.aurellgoods.order.cart;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;

import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import se.aurellgoods.order.OrderProperties;

/**
 * Carts in Redis (CLAUDE.md §2), one hash per shopper: {@code q:<productId>} holds the quantity and {@code o:<productId>}
 * the order the line was added in. Every change is a single atomic command (HINCRBY, HSET, HDEL), so two quick
 * "add" clicks cannot lose an update. An untouched cart expires after {@code order.cart-ttl}.
 */
@Component
@RequiredArgsConstructor
public class CartStore {

    static final String QUANTITY = "q:";
    static final String POSITION = "o:";
    static final String SEQUENCE = "seq";

    private final StringRedisTemplate redis;
    private final OrderProperties properties;

    public record Line(String productId, int quantity) {
    }

    public List<Line> lines(String customerId) {
        Map<String, String> fields = hash().entries(key(customerId));
        List<Line> lines = new ArrayList<>();
        fields.forEach((field, value) -> {
            if (field.startsWith(QUANTITY)) {
                lines.add(new Line(field.substring(QUANTITY.length()), Integer.parseInt(value)));
            }
        });
        lines.sort(Comparator.comparingLong((Line line) -> position(fields, line.productId()))
                .thenComparing(Line::productId));
        return lines;
    }

    public boolean contains(String customerId, String productId) {
        return hash().hasKey(key(customerId), QUANTITY + productId);
    }

    public int lineCount(String customerId) {
        return (int) hash().keys(key(customerId)).stream().filter(field -> field.startsWith(QUANTITY)).count();
    }

    /** Adds to the line's quantity. Returns the new quantity; above {@code max} the change is undone. */
    public long add(String customerId, String productId, int quantity, int max) {
        String key = key(customerId);
        long updated = hash().increment(key, QUANTITY + productId, quantity);
        if (updated > max) {
            hash().increment(key, QUANTITY + productId, -quantity);
        } else if (updated == quantity) {
            hash().putIfAbsent(key, POSITION + productId, String.valueOf(hash().increment(key, SEQUENCE, 1)));
        }
        touch(key);
        return updated;
    }

    public void set(String customerId, String productId, int quantity) {
        String key = key(customerId);
        hash().put(key, QUANTITY + productId, String.valueOf(quantity));
        touch(key);
    }

    public void remove(String customerId, String productId) {
        hash().delete(key(customerId), QUANTITY + productId, POSITION + productId);
    }

    public void clear(String customerId) {
        redis.delete(key(customerId));
    }

    private void touch(String key) {
        redis.expire(key, properties.cartTtl());
    }

    private HashOperations<String, String, String> hash() {
        return redis.opsForHash();
    }

    private static long position(Map<String, String> fields, String productId) {
        String position = fields.get(POSITION + productId);
        return position == null ? Long.MAX_VALUE : Long.parseLong(position);
    }

    static String key(String customerId) {
        return "cart:" + customerId;
    }
}
