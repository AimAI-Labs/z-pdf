package io.github.aimailabs.zpdf.audit;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class AuditLog {
    public static final String DEFAULT_ACTOR = "local";

    private final JdbcClient jdbc;

    public AuditLog(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void record(UUID documentId, UUID versionId, String actor, Action action, Result result, UUID traceId) {
        jdbc.sql("""
                INSERT INTO audit_event (id, document_id, version_id, actor_id, action, result, correlation_id)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """)
                .params(UUID.randomUUID(), documentId, versionId, actor, action.name(), result.name(), traceId)
                .update();
    }

    public enum Action {
        IMPORT, PREVIEW, DOWNLOAD, EDIT, SIGN_REQUEST, SIGN_STATUS, SIGN_TRANSITION, SIGN_REVIEW,
        VERIFY_STATUS, STORAGE_RECONCILE
    }

    public enum Result {
        SUCCEEDED, REJECTED, UNAVAILABLE, UPDATED
    }
}
