package se.aurellgoods.platform.messaging;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

/**
 * For services with Kafka listeners: a saga event is never skipped because a dependency is briefly down. Spring Kafka's
 * default handler tries a failing record ten times with no pause and then logs and skips it, which loses the event. This
 * handler retries it with exponential backoff (1 s, doubling, at most 1 min apart) until it succeeds, holding back the
 * records behind it on the same partition, so per-order ordering is kept.
 *
 * <p>Listeners must therefore throw only for failures that can heal (database, broker or service unavailable).
 * Malformed events are logged and skipped by the listener itself, before any work: a record that always fails blocks
 * its partition until the bug is fixed. Spring Kafka's non-retryable exceptions, such as deserialization errors, are
 * still logged and skipped at once.
 */
@AutoConfiguration(before = KafkaAutoConfiguration.class)
@ConditionalOnClass(DefaultErrorHandler.class)
@EnableConfigurationProperties(KafkaRetryProperties.class)
public class PlatformKafkaAutoConfiguration {

    /** Picked up by Spring Boot's listener container factory. A service's own {@link CommonErrorHandler} replaces it. */
    @Bean
    @ConditionalOnMissingBean(CommonErrorHandler.class)
    DefaultErrorHandler kafkaErrorHandler(KafkaRetryProperties properties) {
        DefaultErrorHandler handler = new DefaultErrorHandler(backOff(properties));
        handler.setRetryListeners(new RetryLogger());
        return handler;
    }

    /** No attempt limit and no elapsed-time limit: the record is retried until it succeeds. */
    static ExponentialBackOff backOff(KafkaRetryProperties properties) {
        ExponentialBackOff backOff = new ExponentialBackOff(properties.initialInterval().toMillis(), properties.multiplier());
        backOff.setMaxInterval(properties.maxInterval().toMillis());
        return backOff;
    }
}
