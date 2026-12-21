package se.aurellgoods.order.clients;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.grpc.ConnectivityState;
import io.grpc.ManagedChannel;
import lombok.extern.slf4j.Slf4j;

import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.context.ApplicationListener;

import se.aurellgoods.platform.clients.ServiceToken;

/**
 * Prepares checkout's gRPC call to inventory-service while order-service starts, before it reports ready. Without it,
 * the first ReserveStock fetched the service token, loaded Netty and connected the channel inside its 3 s deadline:
 * about 0.7 s on an idle machine and enough on a busy one to fail the first checkout with 503.
 * <p>
 * Runs on {@link ApplicationStartedEvent}. It fetches the token, asks the channel to connect and waits up to
 * {@link #TIMEOUT} for it to be ready. If inventory-service is not reachable by then, order-service still starts: the
 * channel goes back to idle, as if never used, so the first checkout connects at once instead of waiting out the
 * reconnect backoff that failed attempts started.
 */
@Slf4j
class InventoryChannelWarmUp implements ApplicationListener<ApplicationStartedEvent> {

    static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final ManagedChannel channel;
    private final ServiceToken token;
    private final Duration timeout;

    InventoryChannelWarmUp(ManagedChannel channel, ServiceToken token) {
        this(channel, token, TIMEOUT);
    }

    InventoryChannelWarmUp(ManagedChannel channel, ServiceToken token, Duration timeout) {
        this.channel = channel;
        this.token = token;
        this.timeout = timeout;
    }

    @Override
    public void onApplicationEvent(ApplicationStartedEvent event) {
        warmUp();
    }

    /** True when the channel is ready. Never throws. */
    boolean warmUp() {
        try {
            token.value();
        } catch (RuntimeException e) {
            log.info("No service token at start-up ({}); the first call to another service fetches it",
                    e.getClass().getSimpleName());
        }
        long start = System.nanoTime();
        if (connect()) {
            log.info("gRPC channel to inventory-service ready in {} ms",
                    Duration.ofNanos(System.nanoTime() - start).toMillis());
            return true;
        }
        channel.enterIdle();
        log.info("inventory-service not reachable within {} s; the first checkout connects to it", timeout.toSeconds());
        return false;
    }

    private boolean connect() {
        CountDownLatch ready = new CountDownLatch(1);
        AtomicBoolean watching = new AtomicBoolean(true);
        watch(channel.getState(true), ready, watching);
        try {
            return ready.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            watching.set(false);
        }
    }

    /** Follows the channel's state until it is ready or the warm-up has stopped watching. */
    private void watch(ConnectivityState state, CountDownLatch ready, AtomicBoolean watching) {
        if (state == ConnectivityState.READY) {
            ready.countDown();
            return;
        }
        channel.notifyWhenStateChanged(state, () -> {
            if (watching.get()) {
                watch(channel.getState(false), ready, watching);
            }
        });
    }
}
