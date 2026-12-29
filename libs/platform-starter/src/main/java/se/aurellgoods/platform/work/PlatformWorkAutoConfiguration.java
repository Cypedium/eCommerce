package se.aurellgoods.platform.work;

import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.rabbitmq.autoconfigure.RabbitAutoConfiguration;
import org.springframework.context.annotation.Bean;

import tools.jackson.databind.json.JsonMapper;

/**
 * For services with RabbitMQ: sends work items with a confirm ({@link WorkPublisher}) and runs them with retries and a
 * dead-letter queue ({@link WorkRunner}), as CLAUDE.md §6 and ADR 0006 require.
 */
@AutoConfiguration(after = RabbitAutoConfiguration.class)
@ConditionalOnClass(RabbitTemplate.class)
@ConditionalOnBean({RabbitTemplate.class, AmqpAdmin.class})
@EnableConfigurationProperties(WorkProperties.class)
public class PlatformWorkAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    WorkTopology workQueueTopology(WorkProperties properties) {
        return new WorkTopology(properties);
    }

    @Bean
    Declarables workExchanges() {
        return new Declarables(WorkTopology.exchanges());
    }

    @Bean
    @ConditionalOnMissingBean
    WorkPublisher workPublisher(RabbitTemplate rabbit, AmqpAdmin admin, JsonMapper json) {
        return new WorkPublisher(rabbit, admin, json);
    }

    @Bean
    @ConditionalOnMissingBean
    WorkRunner workRunner(WorkPublisher publisher, WorkProperties properties) {
        return new WorkRunner(publisher, properties);
    }
}
