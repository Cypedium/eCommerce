package se.aurellgoods.fulfillment.saga;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

/**
 * A saga event is never skipped because RabbitMQ is briefly down: the listener retries the record with exponential
 * backoff (1 s, doubling, at most 1 min apart) until it can queue the work. Malformed events are skipped by the
 * listeners themselves and never reach this handler.
 */
@Configuration(proxyBeanMethods = false)
class KafkaRetryConfiguration {

    @Bean
    CommonErrorHandler kafkaErrorHandler() {
        ExponentialBackOff backOff = new ExponentialBackOff(1_000, 2.0);
        backOff.setMaxInterval(60_000);
        return new DefaultErrorHandler(backOff);
    }
}
