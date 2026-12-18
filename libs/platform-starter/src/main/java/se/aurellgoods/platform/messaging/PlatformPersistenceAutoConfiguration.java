package se.aurellgoods.platform.messaging;

import java.time.Clock;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * For services with a database: migrates the platform schema, provides {@link IdempotentConsumer}, and deletes its
 * expired processed event IDs ({@link ProcessedEventCleanup}).
 */
@AutoConfiguration(after = DataSourceAutoConfiguration.class)
@ConditionalOnClass({JdbcTemplate.class, Flyway.class})
@ConditionalOnBean(DataSource.class)
@EnableConfigurationProperties(ProcessedEventProperties.class)
public class PlatformPersistenceAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    PlatformSchema platformSchema(DataSource dataSource) {
        return new PlatformSchema(dataSource);
    }

    @Bean
    @ConditionalOnMissingBean
    IdempotentConsumer idempotentConsumer(DataSource dataSource, PlatformSchema platformSchema) {
        return new IdempotentConsumer(dataSource);
    }

    @Bean
    @ConditionalOnMissingBean
    ProcessedEventCleanup processedEventCleanup(DataSource dataSource, ProcessedEventProperties properties,
            PlatformSchema platformSchema) {
        return new ProcessedEventCleanup(dataSource, properties, Clock.systemUTC());
    }
}
