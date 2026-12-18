package se.aurellgoods.platform.messaging;

import java.time.Clock;
import java.util.Map;

import javax.sql.DataSource;

import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.transaction.PlatformTransactionManager;

import tools.jackson.databind.json.JsonMapper;

/** For services with a database and Kafka: {@link Outbox} for writes and {@link OutboxRelay} to publish them. */
@AutoConfiguration(after = {PlatformPersistenceAutoConfiguration.class, KafkaAutoConfiguration.class})
@ConditionalOnClass(KafkaTemplate.class)
@ConditionalOnBean({PlatformSchema.class, ProducerFactory.class})
@ConditionalOnProperty(prefix = "platform.outbox", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(OutboxProperties.class)
public class PlatformOutboxAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    Outbox outbox(DataSource dataSource, ObjectProvider<JsonMapper> jsonMapper, PlatformSchema platformSchema,
            ObjectProvider<OutboxRelay> relay) {
        return new Outbox(dataSource, jsonMapper.getIfAvailable(() -> JsonMapper.builder().build()), Clock.systemUTC(),
                () -> relay.ifAvailable(OutboxRelay::wakeUp));
    }

    /**
     * Uses the service's Kafka connection settings, but always with String serializers: the payload is already JSON,
     * whatever serializers the service configures for its own producers.
     */
    @Bean
    @ConditionalOnMissingBean
    OutboxRelay outboxRelay(DataSource dataSource, PlatformTransactionManager transactionManager,
            ProducerFactory<?, ?> producerFactory, OutboxProperties properties, PlatformSchema platformSchema) {
        @SuppressWarnings("unchecked")
        ProducerFactory<String, String> stringProducers = (ProducerFactory<String, String>) producerFactory
                .copyWithConfigurationOverride(Map.of(
                        ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                        ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class));
        return new OutboxRelay(dataSource, transactionManager, stringProducers, properties, Clock.systemUTC());
    }
}
