package se.aurellgoods.payment.payment;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import jakarta.annotation.PreDestroy;

import lombok.extern.slf4j.Slf4j;

import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.springframework.stereotype.Component;

import se.aurellgoods.payment.PaymentProperties;

/**
 * The threads that wait for the payment provider, so that the Kafka listeners never do. Saga events and the sweep job
 * have a pool each: a long sweep does not delay new orders. Work lost here (full queue, crash, shutdown) is not lost:
 * the payment is in the database, and the sweep job finds it. Each busy worker holds a database connection.
 */
@Slf4j
@Component
public class PaymentWorkers {

    static final int QUEUE_CAPACITY = 1000;
    /** Within Kubernetes' default grace period of 30 s. */
    private static final int SHUTDOWN_SECONDS = 20;

    private final PaymentProcessor processor;
    private final ThreadPoolExecutor events;
    private final ThreadPoolExecutor sweep;

    public PaymentWorkers(PaymentProcessor processor, PaymentProperties properties) {
        this.processor = processor;
        this.events = pool("payment-event-", properties.workers(), new ArrayBlockingQueue<>(QUEUE_CAPACITY));
        this.sweep = pool("payment-sweep-", properties.sweepWorkers(), new LinkedBlockingQueue<>());
    }

    /** Advances the payment soon, on another thread. Call it after the payment's transaction has committed. */
    public void advanceSoon(UUID paymentId) {
        try {
            events.execute(() -> advance(paymentId));
        } catch (RejectedExecutionException e) {
            log.warn("Payment {} is left to the sweep job: all payment workers are busy", paymentId);
        }
    }

    /** Advances all payments, a few at a time and in order, and returns when they are done. */
    public void advanceAll(List<UUID> paymentIds) throws InterruptedException {
        sweep.invokeAll(paymentIds.stream().<Callable<Void>>map(id -> () -> {
            advance(id);
            return null;
        }).toList());
    }

    private void advance(UUID paymentId) {
        try {
            processor.advance(paymentId);
        } catch (RuntimeException e) {
            log.warn("Payment {} not advanced yet: {}", paymentId, e.getClass().getSimpleName());
        }
    }

    /** Finishes the provider calls that are running; what is still queued is left to the next sweep. */
    @PreDestroy
    void stop() throws InterruptedException {
        for (ThreadPoolExecutor pool : List.of(events, sweep)) {
            pool.getQueue().clear();
            pool.shutdown();
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SHUTDOWN_SECONDS);
        for (ThreadPoolExecutor pool : List.of(events, sweep)) {
            if (!pool.awaitTermination(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
                log.warn("Stopping while payments are still being advanced; the next sweep continues them");
            }
        }
    }

    private static ThreadPoolExecutor pool(String name, int threads, BlockingQueue<Runnable> queue) {
        return new ThreadPoolExecutor(threads, threads, 0, TimeUnit.SECONDS, queue, new CustomizableThreadFactory(name));
    }
}
