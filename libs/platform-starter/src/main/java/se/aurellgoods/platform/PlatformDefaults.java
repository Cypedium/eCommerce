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
 * </ul>
 */
public class PlatformDefaults implements EnvironmentPostProcessor {

    static final Map<String, Object> DEFAULTS = Map.of("spring.threads.virtual.enabled", "true");

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        DefaultPropertiesPropertySource.addOrMerge(DEFAULTS, environment.getPropertySources());
    }
}
