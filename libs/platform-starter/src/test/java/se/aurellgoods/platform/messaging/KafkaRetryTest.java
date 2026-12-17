package se.aurellgoods.platform.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.stream.LongStream;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.util.backoff.BackOffExecution;
import org.springframework.util.backoff.ExponentialBackOff;

@ExtendWith(OutputCaptureExtension.class)
class KafkaRetryTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(PlatformKafkaAutoConfiguration.class, KafkaAutoConfiguration.class));

    @Test
    void listenerContainersUseTheBackoffHandler() {
        runner.run(context -> {
            DefaultErrorHandler handler = context.getBean(DefaultErrorHandler.class);
            assertThat(context.getBean(ConcurrentKafkaListenerContainerFactory.class).createContainer("order.placed")
                    .getCommonErrorHandler()).isSameAs(handler);
        });
    }

    @Test
    void waitsOneSecondDoublingUpToOneMinuteAndNeverGivesUp() {
        runner.run(context -> {
            BackOffExecution execution = PlatformKafkaAutoConfiguration.backOff(context.getBean(KafkaRetryProperties.class)).start();
            long[] waits = LongStream.range(0, 100).map(attempt -> execution.nextBackOff()).toArray();

            assertThat(waits).startsWith(1_000, 2_000, 4_000, 8_000, 16_000, 32_000, 60_000, 60_000)
                    .doesNotContain(BackOffExecution.STOP);
            assertThat(LongStream.of(waits).max()).hasValue(60_000);
        });
    }

    @Test
    void backoffIsConfigurable() {
        runner.withPropertyValues("platform.kafka.retry.initial-interval=200ms", "platform.kafka.retry.multiplier=3",
                "platform.kafka.retry.max-interval=10s").run(context -> {
                    ExponentialBackOff backOff = PlatformKafkaAutoConfiguration.backOff(context.getBean(KafkaRetryProperties.class));
                    assertThat(backOff.getInitialInterval()).isEqualTo(200);
                    assertThat(backOff.getMultiplier()).isEqualTo(3.0);
                    assertThat(backOff.getMaxInterval()).isEqualTo(Duration.ofSeconds(10).toMillis());
                });
    }

    @Test
    void rejectsABackoffThatCannotWork() {
        runner.withPropertyValues("platform.kafka.retry.initial-interval=0s").run(context -> assertThat(context)
                .hasFailed().getFailure().rootCause().hasMessageContaining("initial-interval must be positive"));
        runner.withPropertyValues("platform.kafka.retry.multiplier=0.5").run(context -> assertThat(context)
                .hasFailed().getFailure().rootCause().hasMessageContaining("multiplier must be at least 1"));
        runner.withPropertyValues("platform.kafka.retry.max-interval=500ms").run(context -> assertThat(context)
                .hasFailed().getFailure().rootCause().hasMessageContaining("max-interval must not be below"));
    }

    @Test
    void backsOffWhenServiceHasItsOwnHandler() {
        runner.withUserConfiguration(OwnHandler.class).run(context -> {
            assertThat(context).doesNotHaveBean(DefaultErrorHandler.class).hasSingleBean(CommonErrorHandler.class);
            assertThat(context.getBean(ConcurrentKafkaListenerContainerFactory.class).createContainer("order.placed")
                    .getCommonErrorHandler()).isSameAs(OwnHandler.HANDLER);
        });
    }

    @Test
    void logsEachFailedAttemptWithTheCauseButNotThePayload(CapturedOutput output) {
        RetryLogger logger = new RetryLogger();
        ConsumerRecord<String, String> record = new ConsumerRecord<>("order.placed", 2, 41, "order-7", "{\"email\":\"anna@example.com\"}");
        Exception failure = new ListenerExecutionFailedException("Listener failed", new IllegalStateException("database down"));

        logger.failedDelivery(record, failure, 1);
        logger.failedDelivery(record, failure, 2);

        assertThat(output).contains("Kafka record order.placed-2@41 (key order-7) failed, retrying with backoff")
                .contains("Kafka record order.placed-2@41 (key order-7) failed attempt 2, retrying with backoff: "
                        + "java.lang.IllegalStateException: database down")
                .contains("\tat " + KafkaRetryTest.class.getName())
                .doesNotContain("anna@example.com");
    }

    @Test
    void skippedWithoutSpringKafka() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(PlatformKafkaAutoConfiguration.class))
                .withClassLoader(new FilteredClassLoader(DefaultErrorHandler.class))
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(KafkaRetryProperties.class));
    }

    @Configuration(proxyBeanMethods = false)
    static class OwnHandler {
        static final CommonErrorHandler HANDLER = new CommonErrorHandler() {
        };

        @Bean
        CommonErrorHandler ownHandler() {
            return HANDLER;
        }
    }
}
