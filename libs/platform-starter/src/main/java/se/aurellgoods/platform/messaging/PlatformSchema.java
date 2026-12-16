package se.aurellgoods.platform.messaging;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.InitializingBean;

/**
 * Migrates the platform tables (outbox, processed events) into their own {@value #SCHEMA} schema, with their own
 * Flyway history. A service's own migrations and history stay in its default schema, so the two never collide.
 */
public class PlatformSchema implements InitializingBean {

    public static final String SCHEMA = "platform";
    static final String LOCATION = "classpath:db/platform";

    private final DataSource dataSource;

    public PlatformSchema(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public void afterPropertiesSet() {
        Flyway.configure()
                .dataSource(dataSource)
                .schemas(SCHEMA)
                .createSchemas(true)
                .locations(LOCATION)
                .load()
                .migrate();
    }
}
