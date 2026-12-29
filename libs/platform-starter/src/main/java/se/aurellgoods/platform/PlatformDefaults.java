package se.aurellgoods.platform;

import java.util.Map;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.DefaultPropertiesPropertySource;
import org.springframework.core.env.ConfigurableEnvironment;

/**
 * Spring Boot settings every service gets from the starter. They are added as default properties, the lowest
 * precedence, so a service's application.yml or an environment variable still overrides each one.
 *
 * <ul>
 *   <li>{@code spring.threads.virtual.enabled}: requests, {@code @Scheduled} jobs and Kafka and RabbitMQ listeners run
 *   on virtual threads. The services block on I/O (JDBC, HTTP, gRPC), and a blocked virtual thread frees its carrier
 *   thread, so waiting requests no longer use up a fixed pool. The database pool still limits concurrent queries.</li>
 *   <li>{@code spring.rabbitmq.*}: {@code WorkPublisher} waits for the broker's confirm. RabbitMQ also confirms a message
 *   that no queue received, so those are returned (mandatory) and count as not sent. Without these settings such work
 *   would be lost silently.</li>
 * </ul>
 */
public class PlatformDefaults implements EnvironmentPostProcessor {

    static final Map<String, Object> DEFAULTS = Map.of(
            "spring.threads.virtual.enabled", "true",
            "spring.rabbitmq.publisher-confirm-type", "correlated",
            "spring.rabbitmq.publisher-returns", "true",
            "spring.rabbitmq.template.mandatory", "true");

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        DefaultPropertiesPropertySource.addOrMerge(DEFAULTS, environment.getPropertySources());
    }
}
