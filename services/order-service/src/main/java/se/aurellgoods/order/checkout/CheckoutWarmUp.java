package se.aurellgoods.order.checkout;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import jakarta.persistence.EntityManager;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import se.aurellgoods.order.cart.CartStore;
import se.aurellgoods.order.order.Order;
import se.aurellgoods.order.order.OrderLine;
import se.aurellgoods.order.order.OrderQueries;
import se.aurellgoods.order.order.OrderView;
import se.aurellgoods.order.order.ShippingAddress;

/**
 * Prepares checkout's database and Redis access while order-service starts, before it reports ready. Without it, the
 * first checkout after a start paid for Hibernate building its first query (about 0.45 s), its first insert (about
 * 0.15 s), and Lettuce opening the Redis connection (about 1.5 s, paid by whichever cart or checkout call came first).
 * <p>
 * Runs on {@link ApplicationStartedEvent} and does what checkout does, without leaving a trace:
 * <ul>
 * <li>looks up an order that does not exist, the same query as checkout's Idempotency-Key check;</li>
 * <li>inserts a throwaway order, flushes it and rolls the transaction back. It takes no order number from the
 * sequence and writes no outbox event;</li>
 * <li>reads the cart of a customer that does not exist.</li>
 * </ul>
 * Each step that fails is logged and skipped. If the steps take longer than {@link #TIMEOUT}, order-service starts
 * anyway; they finish in the background.
 */
@Slf4j
@Component
class CheckoutWarmUp implements ApplicationListener<ApplicationStartedEvent> {

    static final Duration TIMEOUT = Duration.ofSeconds(10);
    /** Not a real customer ID: the identity provider's subjects are UUIDs. */
    static final String CUSTOMER = "platform-warm-up";

    private final OrderQueries queries;
    private final CartStore cart;
    private final EntityManager entityManager;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final Duration timeout;

    @Autowired
    CheckoutWarmUp(OrderQueries queries, CartStore cart, EntityManager entityManager,
            PlatformTransactionManager transactionManager, Clock clock) {
        this(queries, cart, entityManager, transactionManager, clock, TIMEOUT);
    }

    CheckoutWarmUp(OrderQueries queries, CartStore cart, EntityManager entityManager,
            PlatformTransactionManager transactionManager, Clock clock, Duration timeout) {
        this.queries = queries;
        this.cart = cart;
        this.entityManager = entityManager;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.timeout = timeout;
    }

    @Override
    public void onApplicationEvent(ApplicationStartedEvent event) {
        warmUp();
    }

    /** True when every step worked within the timeout. Never throws. */
    boolean warmUp() {
        FutureTask<Boolean> steps = new FutureTask<>(this::runSteps);
        Thread.ofVirtual().name("checkout-warm-up").start(steps);
        try {
            return steps.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            // runSteps() never throws, so this is the timeout.
        }
        log.info("Checkout warm-up not done within {} s; it goes on in the background", timeout.toSeconds());
        return false;
    }

    private boolean runSteps() {
        boolean read = step("database read", () -> queries.customerOrder(CUSTOMER, UUID.randomUUID()));
        boolean write = step("database write", this::insertAndRollBack);
        boolean redis = step("Redis read", () -> cart.lines(CUSTOMER));
        return read && write && redis;
    }

    private boolean step(String name, Supplier<?> work) {
        long start = System.nanoTime();
        try {
            work.get();
            log.info("Checkout warm-up: {} in {} ms", name, Duration.ofNanos(System.nanoTime() - start).toMillis());
            return true;
        } catch (RuntimeException e) {
            log.info("Checkout warm-up: {} failed ({}); the first checkout does it", name,
                    e.getClass().getSimpleName());
            return false;
        }
    }

    private OrderView insertAndRollBack() {
        return transactions.execute(status -> {
            status.setRollbackOnly();
            Order order = Order.placed(UUID.randomUUID(), "WARM-UP-" + UUID.randomUUID().toString().substring(0, 8),
                    CUSTOMER, "warm-up@invalid", List.of(new OrderLine("warm-up", "warm-up", 1, 0)), "SEK",
                    new ShippingAddress("warm-up", "warm-up", "00000", "warm-up", "SE", "warm-up@invalid", null),
                    "http://warm-up.invalid", clock.instant());
            entityManager.persist(order);
            entityManager.flush();
            return OrderView.of(order);
        });
    }
}
