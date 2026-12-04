package io.github.aimailabs.zpdf.signing;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class SigningMetrics {
    private final JdbcClient jdbc;
    private volatile Snapshot snapshot = new Snapshot(false, 0, 0, 0);

    SigningMetrics(JdbcClient jdbc, MeterRegistry meters) {
        this.jdbc = jdbc;
        meters.gauge("zpdf.sign.unknown", this, metric -> metric.snapshot.available() ? metric.snapshot.unknown() : Double.NaN);
        meters.gauge("zpdf.sign.quarantined", this,
                metric -> metric.snapshot.available() ? metric.snapshot.quarantined() : Double.NaN);
        meters.gauge("zpdf.sign.active.oldest.seconds", this,
                metric -> metric.snapshot.available() ? metric.snapshot.oldestSeconds() : Double.NaN);
    }

    @Scheduled(fixedDelay = 60_000)
    void refresh() {
        try {
            snapshot = jdbc.sql("""
                    SELECT count(*) FILTER (WHERE state = 'UNKNOWN') AS unknown,
                        count(*) FILTER (WHERE state = 'QUARANTINED') AS quarantined,
                        coalesce(extract(epoch FROM (now() - min(created_at))), 0) AS oldest_seconds
                    FROM sign_request WHERE state IN ('REQUESTED', 'DISPATCHING', 'PENDING', 'UNKNOWN',
                        'VERIFYING', 'QUARANTINED')
                    """)
                    .query((row, index) -> new Snapshot(true, row.getLong("unknown"), row.getLong("quarantined"),
                            row.getDouble("oldest_seconds")))
                    .single();
        } catch (DataAccessException e) {
            snapshot = new Snapshot(false, 0, 0, 0);
        }
    }

    private record Snapshot(boolean available, long unknown, long quarantined, double oldestSeconds) {
    }
}
