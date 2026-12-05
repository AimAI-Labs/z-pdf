package io.github.aimailabs.zpdf.config;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
class WorkbenchReadiness implements HealthIndicator {
    // Later versions may remain compatible with this release during rollback.
    private static final String REQUIRED_SCHEMA_VERSION = "7";
    private final JdbcClient jdbc;

    WorkbenchReadiness(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Health health() {
        try {
            boolean ready = jdbc.sql("""
                    SELECT current_setting('server_version_num')::int / 10000 = 18
                        AND EXISTS (SELECT 1 FROM flyway_schema_history WHERE version = ? AND success)
                    """)
                    .param(REQUIRED_SCHEMA_VERSION).query(Boolean.class).single();
            return ready ? Health.up().build() : Health.down().build();
        } catch (DataAccessException e) {
            return Health.down().build();
        }
    }
}
