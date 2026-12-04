package io.github.aimailabs.zpdf.signing;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.github.aimailabs.zpdf.storage.PdfStorage;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Repository;

@Repository
class SigningRequests {
    private final JdbcClient jdbc;

    SigningRequests(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    enum State {
        REQUESTED, DISPATCHING, PENDING, UNKNOWN, VERIFYING, QUARANTINED, SUCCEEDED, FAILED
    }

    record Request(UUID id, UUID documentId, UUID versionId, byte[] inputSha256, String actor, byte[] fingerprint,
            String providerKey, State state, long stateVersion, String providerReference, SigningGateway.Placement placement,
            PdfStorage.Stored candidate, UUID resultVersionId, UUID traceId, String code, Instant createdAt) {
        SigningGateway.Input input() {
            return new SigningGateway.Input(id, documentId, versionId, HexFormat.of().formatHex(inputSha256), placement);
        }
    }

    Optional<Request> byKey(UUID documentId, String requestKey) {
        return jdbc.sql("SELECT * FROM sign_request WHERE document_id = ? AND request_key = ?")
                .params(documentId, requestKey).query(SigningRequests::map).optional();
    }

    Optional<Request> byId(UUID documentId, UUID id) {
        return jdbc.sql("SELECT * FROM sign_request WHERE document_id = ? AND id = ?")
                .params(documentId, id).query(SigningRequests::map).optional();
    }

    List<Request> recent(UUID documentId, String actor, boolean includeOtherActors) {
        return jdbc.sql("""
                SELECT * FROM sign_request WHERE document_id = :document
                    AND (:includeOtherActors OR actor_id = :actor)
                ORDER BY created_at DESC, id DESC LIMIT 20
                """)
                .param("document", documentId)
                .param("includeOtherActors", includeOtherActors)
                .param("actor", actor)
                .query(SigningRequests::map).list();
    }

    Optional<Request> reschedule(Request request) {
        return jdbc.sql("""
                UPDATE sign_request SET next_check_at = now(), claimed_until = NULL,
                    state_version = state_version + 1, code = 'SIGN_RECHECK_SCHEDULED', updated_at = now()
                WHERE id = ? AND state_version = ? AND state IN ('PENDING', 'UNKNOWN', 'VERIFYING')
                    AND (claimed_until IS NULL OR claimed_until <= now())
                RETURNING *
                """)
                .params(request.id(), request.stateVersion())
                .query(SigningRequests::map).optional();
    }

    void review(UUID requestId, String actor, String action, String evidence, UUID traceId) {
        jdbc.sql("""
                INSERT INTO sign_review_evidence (id, request_id, reviewer_id, action, evidence_reference, correlation_id)
                VALUES (?, ?, ?, ?, ?, ?)
                """)
                .params(UUID.randomUUID(), requestId, actor, action, evidence, traceId)
                .update();
    }

    Request create(UUID id, UUID documentId, UUID versionId, byte[] inputSha256, String actor, String requestKey,
            byte[] fingerprint, String providerKey, SigningGateway.Placement placement, UUID traceId) {
        return jdbc.sql("""
                INSERT INTO sign_request (id, document_id, input_version_id, input_sha256, actor_id, request_key,
                    input_fingerprint, provider_key, state, placement_page, placement_rect, next_check_at, correlation_id)
                VALUES (:id, :document, :version, :sha, :actor, :key,
                    :fingerprint, :provider, 'REQUESTED', :page, :rect, now(), :trace)
                RETURNING *
                """)
                .param("id", id)
                .param("document", documentId)
                .param("version", versionId)
                .param("sha", inputSha256)
                .param("actor", actor)
                .param("key", requestKey)
                .param("fingerprint", fingerprint)
                .param("provider", providerKey)
                .param("page", placement == null ? null : placement.pageIndex())
                .param("rect", placement == null ? null : new SqlArrayValue("float8", placement.rect().toArray(Double[]::new)))
                .param("trace", traceId)
                .query(SigningRequests::map).single();
    }

    Optional<Request> claim(String activeProvider, Instant now, Instant leaseUntil) {
        return jdbc.sql("""
                WITH due AS (
                    SELECT id FROM sign_request
                    WHERE (claimed_until IS NULL OR claimed_until <= :now) AND (
                        state = 'DISPATCHING'
                        OR (next_check_at <= :now AND (
                            state IN ('PENDING', 'UNKNOWN', 'VERIFYING')
                            OR (state = 'REQUESTED' AND provider_key = :activeProvider)
                        ))
                    )
                    ORDER BY CASE WHEN state = 'DISPATCHING' THEN 0 ELSE 1 END, next_check_at, id
                    LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE sign_request r SET claimed_until = :lease, state_version = state_version + 1
                FROM due WHERE r.id = due.id
                RETURNING r.*
                """)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("lease", leaseUntil.atOffset(ZoneOffset.UTC))
                .param("activeProvider", activeProvider)
                .query(SigningRequests::map).optional();
    }

    Optional<Request> update(Request old, State next, String providerRef, String code, PdfStorage.Stored candidate,
            UUID resultVersion, Instant nextCheck, Instant leaseUntil) {
        return jdbc.sql("""
                UPDATE sign_request SET state = :next, state_version = state_version + 1, provider_ref = :reference,
                    code = :code, candidate_file_key = :candidate, candidate_byte_length = :bytes, candidate_sha256 = :hash,
                    result_version_id = :result, next_check_at = :checkAt, claimed_until = :lease, updated_at = now()
                WHERE id = :id AND document_id = :document AND state = :previous AND state_version = :revision
                RETURNING *
                """)
                .param("next", next.name())
                .param("reference", providerRef)
                .param("code", code)
                .param("candidate", candidate == null ? null : candidate.key())
                .param("bytes", candidate == null ? null : candidate.size())
                .param("hash", candidate == null ? null : candidate.sha256())
                .param("result", resultVersion)
                .param("checkAt", nextCheck == null ? null : nextCheck.atOffset(ZoneOffset.UTC))
                .param("lease", leaseUntil == null ? null : leaseUntil.atOffset(ZoneOffset.UTC))
                .param("id", old.id())
                .param("document", old.documentId())
                .param("previous", old.state().name())
                .param("revision", old.stateVersion())
                .query(SigningRequests::map).optional();
    }

    private static Request map(ResultSet row, int index) throws SQLException {
        var coordinates = row.getArray("placement_rect");
        SigningGateway.Placement placement = null;
        if (coordinates != null) {
            try {
                placement = new SigningGateway.Placement(row.getInt("placement_page"),
                        Arrays.stream((Object[]) coordinates.getArray()).map(value -> ((Number) value).doubleValue()).toList());
            } finally {
                coordinates.free();
            }
        }
        UUID key = row.getObject("candidate_file_key", UUID.class);
        var candidate = key == null ? null : new PdfStorage.Stored(key, row.getLong("candidate_byte_length"),
                row.getBytes("candidate_sha256"));
        return new Request(row.getObject("id", UUID.class), row.getObject("document_id", UUID.class),
                row.getObject("input_version_id", UUID.class), row.getBytes("input_sha256"), row.getString("actor_id"),
                row.getBytes("input_fingerprint"), row.getString("provider_key"), State.valueOf(row.getString("state")),
                row.getLong("state_version"), row.getString("provider_ref"), placement, candidate,
                row.getObject("result_version_id", UUID.class), row.getObject("correlation_id", UUID.class),
                row.getString("code"), row.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
