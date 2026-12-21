package se.aurellgoods.order.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import se.aurellgoods.order.cart.CartStore;
import se.aurellgoods.order.order.Order;
import se.aurellgoods.order.order.OrderQueries;

class CheckoutWarmUpTest {

    private final OrderQueries queries = mock(OrderQueries.class);
    private final CartStore cart = mock(CartStore.class);
    private final EntityManager entityManager = mock(EntityManager.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-21T10:00:00Z"), ZoneOffset.UTC);

    CheckoutWarmUpTest() {
        when(transactions.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        when(queries.customerOrder(eq(CheckoutWarmUp.CUSTOMER), any())).thenReturn(Optional.empty());
        when(cart.lines(CheckoutWarmUp.CUSTOMER)).thenReturn(List.of());
    }

    private CheckoutWarmUp warmUp(Duration timeout) {
        return new CheckoutWarmUp(queries, cart, entityManager, transactions, clock, timeout);
    }

    @Test
    void runsCheckoutsQueriesAndRollsTheInsertBack() {
        assertThat(warmUp(CheckoutWarmUp.TIMEOUT).warmUp()).isTrue();

        verify(queries).customerOrder(eq(CheckoutWarmUp.CUSTOMER), any(UUID.class));
        ArgumentCaptor<Order> inserted = ArgumentCaptor.forClass(Order.class);
        verify(entityManager).persist(inserted.capture());
        verify(entityManager).flush();
        assertThat(inserted.getValue().getCustomerId()).isEqualTo(CheckoutWarmUp.CUSTOMER);
        assertThat(inserted.getValue().getNumber()).startsWith("WARM-UP-").hasSizeLessThanOrEqualTo(20);
        assertThat(inserted.getValue().getCreatedAt()).isEqualTo(clock.instant());
        // TransactionTemplate hands a rollback-only status to commit(); the transaction manager then rolls it back.
        ArgumentCaptor<TransactionStatus> ended = ArgumentCaptor.forClass(TransactionStatus.class);
        verify(transactions).commit(ended.capture());
        assertThat(ended.getValue().isRollbackOnly()).isTrue();
        verify(cart).lines(CheckoutWarmUp.CUSTOMER);
    }

    @Test
    void aFailedStepDoesNotStopTheOthers() {
        when(queries.customerOrder(any(), any())).thenThrow(new DataAccessResourceFailureException("down"));
        doThrow(new DataAccessResourceFailureException("down")).when(entityManager).flush();

        assertThat(warmUp(CheckoutWarmUp.TIMEOUT).warmUp()).isFalse();

        verify(transactions).rollback(any());
        verify(transactions, never()).commit(any());
        verify(cart).lines(CheckoutWarmUp.CUSTOMER);
    }

    @Test
    void aRedisFailureIsReported() {
        when(cart.lines(any())).thenThrow(new IllegalStateException("no Redis"));

        assertThat(warmUp(CheckoutWarmUp.TIMEOUT).warmUp()).isFalse();
    }

    @Test
    void givesUpWaitingAfterTheTimeout() throws InterruptedException {
        CountDownLatch release = new CountDownLatch(1);
        when(cart.lines(any())).thenAnswer(call -> {
            release.await();
            return List.of();
        });
        try {
            long start = System.nanoTime();
            assertThat(warmUp(Duration.ofMillis(200)).warmUp()).isFalse();
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
        } finally {
            release.countDown();
        }
    }

    @Test
    void runsOnStartUp() {
        warmUp(CheckoutWarmUp.TIMEOUT).onApplicationEvent(null);

        verify(cart).lines(CheckoutWarmUp.CUSTOMER);
    }
}
