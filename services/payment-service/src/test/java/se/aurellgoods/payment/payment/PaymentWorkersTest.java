package se.aurellgoods.payment.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import se.aurellgoods.payment.PaymentProperties;

class PaymentWorkersTest {

    private static final long WAIT_MILLIS = 5_000;

    private final PaymentProcessor processor = mock(PaymentProcessor.class);
    private final CountDownLatch providerAnswers = new CountDownLatch(1);
    private final PaymentWorkers workers = new PaymentWorkers(processor, new PaymentProperties("simulator",
            URI.create("http://localhost"), Duration.ofMinutes(15), 2500, 1, 1, null));

    @AfterEach
    void stop() throws InterruptedException {
        providerAnswers.countDown();
        workers.stop();
    }

    @Test
    void aFullQueueNeitherBlocksNorFailsTheCaller() {
        doAnswer(call -> waitForProvider()).when(processor).advance(any());

        assertThatCode(() -> {
            for (int i = 0; i < PaymentWorkers.QUEUE_CAPACITY + 10; i++) {
                workers.advanceSoon(UUID.randomUUID());
            }
        }).doesNotThrowAnyException();
    }

    @Test
    void eventsAreHandledWhileTheSweepWaitsForTheProvider() throws InterruptedException {
        UUID swept = UUID.randomUUID();
        UUID fresh = UUID.randomUUID();
        doAnswer(call -> waitForProvider()).when(processor).advance(swept);
        Thread sweep = Thread.ofVirtual().start(() -> {
            try {
                workers.advanceAll(List.of(swept));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        verify(processor, timeout(WAIT_MILLIS)).advance(swept);

        workers.advanceSoon(fresh);

        verify(processor, timeout(WAIT_MILLIS)).advance(fresh);
        assertThat(sweep.isAlive()).as("the sweep waits until its payments are done").isTrue();
        providerAnswers.countDown();
        assertThat(sweep.join(Duration.ofMillis(WAIT_MILLIS))).isTrue();
    }

    @Test
    void oneFailingPaymentDoesNotStopTheOthers() throws InterruptedException {
        List<UUID> ids = Stream.generate(UUID::randomUUID).limit(3).toList();
        doThrow(new IllegalStateException("boom")).when(processor).advance(ids.getFirst());

        workers.advanceAll(ids);

        for (UUID id : ids) {
            verify(processor).advance(id);
        }
    }

    private Object waitForProvider() throws InterruptedException {
        providerAnswers.await();
        return null;
    }
}
