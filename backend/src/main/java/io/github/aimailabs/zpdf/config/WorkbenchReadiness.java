package io.github.aimailabs.zpdf.config;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
class WorkbenchReadiness implements HealthIndicator {
    // Later versions may remain compatible with this release during rollback.
    private static final String REQUIRED_SCHEMA_VERSION = "6";
    private final JdbcClient jdbc;
    private final boolean identityReady;

    WorkbenchReadiness(JdbcClient jdbc, Environment environment, SecurityConfig.IdentityMode mode) {
        this.jdbc = jdbc;
        identityReady = !environment.matchesProfiles("prod") || mode == SecurityConfig.IdentityMode.OIDC;
    }

    @Override
    public Health health() {
        if (!identityReady) {
            return Health.down().build();
        }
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
