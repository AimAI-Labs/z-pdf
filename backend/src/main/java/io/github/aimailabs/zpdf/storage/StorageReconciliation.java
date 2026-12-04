package io.github.aimailabs.zpdf.storage;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import io.github.aimailabs.zpdf.audit.AuditLog;
import io.github.aimailabs.zpdf.storage.PdfStorage.Location;
import io.github.aimailabs.zpdf.storage.PdfStorage.OrphanCandidate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class StorageReconciliation {
    private static final Logger log = LoggerFactory.getLogger(StorageReconciliation.class);
    private static final Duration PROTECTION = Duration.ofHours(24);
    private static final int OBJECT_BATCH = 128;
    private static final int VERIFY_BATCH = 8;

    private final JdbcClient jdbc;
    private final PdfStorage storage;
    private final AuditLog audit;
    private final TransactionTemplate transactions;
    private UUID lastChecked;
    private int prefix;

    StorageReconciliation(JdbcClient jdbc, PdfStorage storage, AuditLog audit, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.storage = storage;
        this.audit = audit;
        this.transactions = transactions;
    }

    @Scheduled(initialDelay = 60_000, fixedDelay = 60_000)
    void verifyReferencedFiles() {
        UUID traceId = UUID.randomUUID();
        try {
            var batch = readNextBatch();
            for (var reference : batch) {
                verify(reference, traceId);
                lastChecked = reference.fileKey();
            }
            if (batch.size() < VERIFY_BATCH) {
                lastChecked = null;
            }
        } catch (RuntimeException e) {
            log.warn("PDF integrity scan interrupted traceId={} type={}", traceId, e.getClass().getSimpleName());
        }
    }

    @Scheduled(initialDelay = 90_000, fixedDelay = 60_000)
    void isolateUnreferencedFiles() {
        String currentPrefix = Integer.toHexString(prefix);
        Instant cutoff = Instant.now().minus(PROTECTION);
        UUID traceId = UUID.randomUUID();
        try {
            for (var location : Location.values()) {
                var entries = new ArrayList<OrphanCandidate>(OBJECT_BATCH);
                storage.scan(location, currentPrefix, cutoff, entry -> {
                    entries.add(entry);
                    if (entries.size() == OBJECT_BATCH) {
                        checkOrphans(location, entries, cutoff, traceId);
                        entries.clear();
                    }
                });
                checkOrphans(location, entries, cutoff, traceId);
            }
            if (prefix == 0) {
                storage.isolateOldStaging(cutoff);
            }
            prefix = (prefix + 1) % 16;
        } catch (IOException | RuntimeException e) {
            log.warn("PDF orphan scan interrupted traceId={} type={}", traceId, e.getClass().getSimpleName());
        }
    }

    private List<Reference> readNextBatch() {
        var query = jdbc.sql("""
                SELECT file_key, document_id, id, byte_length, sha256 FROM document_version
                """ + (lastChecked == null ? "" : " WHERE file_key > :cursor")
                + " ORDER BY file_key LIMIT :amount")
                .param("amount", VERIFY_BATCH);
        if (lastChecked != null) {
            query.param("cursor", lastChecked);
        }
        return query.query((row, index) -> new Reference(row.getObject("file_key", UUID.class),
                row.getObject("document_id", UUID.class), row.getObject("id", UUID.class),
                row.getLong("byte_length"), row.getBytes("sha256"))).list();
    }

    private void verify(Reference reference, UUID traceId) {
        try {
            storage.checked(reference.fileKey(), reference.length(), reference.sha256());
        } catch (PdfStorage.IntegrityFailure e) {
            noteCorruption(reference, traceId);
            return;
        } catch (IOException e) {
            log.warn("PDF storage read failed traceId={} type={}", traceId, e.getClass().getSimpleName());
            return;
        }
        jdbc.sql("DELETE FROM pdf_integrity_issue WHERE file_key = ?").param(reference.fileKey()).update();
    }

    private void noteCorruption(Reference reference, UUID traceId) {
        var inserted = transactions.execute(status -> {
            boolean created = jdbc.sql("""
                    INSERT INTO pdf_integrity_issue (file_key, correlation_id) VALUES (?, ?) ON CONFLICT DO NOTHING
                    """)
                    .params(reference.fileKey(), traceId).update() == 1;
            if (created) {
                audit.record(reference.documentId(), reference.versionId(), "system:storage",
                        AuditLog.Action.STORAGE_RECONCILE, AuditLog.Result.UNAVAILABLE, traceId);
            }
            return created;
        });
        if (Boolean.TRUE.equals(inserted)) {
            log.error("PDF object failed integrity verification traceId={}", traceId);
        }
    }

    private void checkOrphans(Location location, List<OrphanCandidate> entries, Instant cutoff, UUID traceId) {
        if (entries.isEmpty()) {
            return;
        }
        String sql = location == Location.OBJECT
                ? "SELECT file_key FROM document_version WHERE file_key IN (:keys)"
                : "SELECT candidate_file_key FROM sign_request WHERE candidate_file_key IN (:keys)";
        var keys = entries.stream().map(OrphanCandidate::key).toList();
        var retained = new HashSet<>(jdbc.sql(sql).param("keys", keys).query(UUID.class).list());
        int isolated = 0;
        for (var candidate : entries) {
            if (!retained.contains(candidate.key())) {
                try {
                    if (storage.isolateOrphan(candidate.path(), cutoff)) {
                        isolated++;
                    }
                } catch (IOException e) {
                    log.warn("Could not isolate unreferenced PDF work traceId={} type={}", traceId,
                            e.getClass().getSimpleName());
                }
            }
        }
        if (isolated > 0) {
            log.info("Unreferenced PDF work isolated traceId={} count={}", traceId, isolated);
        }
    }

    private record Reference(UUID fileKey, UUID documentId, UUID versionId, long length, byte[] sha256) {
    }
}
