package io.github.aimailabs.zpdf.documents;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import io.github.aimailabs.zpdf.api.ApiProblem;
import io.github.aimailabs.zpdf.pdf.PdfInspection;
import io.github.aimailabs.zpdf.pdf.RegisteredTemplates;
import io.github.aimailabs.zpdf.storage.PdfStorage;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class DocumentStore {
    private static final String READABLE = """
            (d.owner_id = :actor OR EXISTS (SELECT 1 FROM document_access a
                WHERE a.document_id = d.id AND a.subject_id = :actor AND a.permission = 'READ'))
            """;

    private static final String VERSION = """
            v.*, EXISTS (SELECT 1 FROM pdf_integrity_issue i WHERE i.file_key = v.file_key) AS integrity_issue,
            (SELECT t.mapping ->> 'generatorKey' FROM template_revision t
                WHERE t.template_key = v.template_key AND t.revision = v.template_revision
                    AND t.status = 'APPROVED') AS template_generator
            """;

    private static final String DOCUMENT_SELECT = """
            SELECT d.name, d.created_at document_created_at, d.next_version_no,
            """ + VERSION + """
                ,
                (d.owner_id = :actor OR EXISTS (SELECT 1 FROM document_access a
                    WHERE a.document_id = d.id AND a.subject_id = :actor AND a.permission = 'EDIT')) AS can_edit,
                EXISTS (SELECT 1 FROM document_access a WHERE a.document_id = d.id
                    AND a.subject_id = :actor AND a.permission = 'SIGN') AS can_sign,
                EXISTS (SELECT 1 FROM document_access a WHERE a.document_id = d.id
                    AND a.subject_id = :actor AND a.permission = 'VERIFY') AS can_verify,
                EXISTS (SELECT 1 FROM sign_request r WHERE r.document_id = d.id AND r.state IN
                    ('REQUESTED', 'DISPATCHING', 'PENDING', 'UNKNOWN', 'VERIFYING', 'QUARANTINED')) AS locked
            FROM document d JOIN document_version v ON v.document_id = d.id AND v.id = d.current_version_id
            WHERE
            """ + READABLE;

    private final JdbcClient jdbc;

    public DocumentStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Current current(UUID documentId, String actor, boolean lock) {
        if (lock) {
            jdbc.sql("SELECT d.id FROM document d WHERE d.id = :documentId AND " + READABLE + " FOR UPDATE")
                    .param("actor", actor)
                    .param("documentId", documentId)
                    .query(UUID.class)
                    .optional()
                    .orElseThrow(ApiProblem::notFound);
        }
        return jdbc.sql(DOCUMENT_SELECT + " AND d.id = :documentId")
                .param("actor", actor)
                .param("documentId", documentId)
                .query(DocumentStore::mapCurrent)
                .optional()
                .orElseThrow(ApiProblem::notFound);
    }

    public void lockForSigningWorker(UUID documentId) {
        jdbc.sql("SELECT id FROM document WHERE id = ? FOR UPDATE")
                .param(documentId)
                .query(UUID.class)
                .single();
    }

    public Current lockedSigningDocument(UUID documentId) {
        lockForSigningWorker(documentId);
        String owner = jdbc.sql("SELECT owner_id FROM document WHERE id = ?")
                .param(documentId)
                .query(String.class)
                .single();
        return current(documentId, owner, false);
    }

    public List<Current> list(String actor, Instant beforeTime, UUID beforeId, Boolean hasSignature, int limit) {
        String cursor = beforeTime == null ? "" : " AND (d.created_at, d.id) < (:beforeTime, :beforeId)";
        String status = hasSignature == null ? "" : " AND v.has_signature = :hasSignature";
        var statement = jdbc.sql(DOCUMENT_SELECT + cursor + status + " ORDER BY d.created_at DESC, d.id DESC LIMIT :limit")
                .param("actor", actor)
                .param("limit", limit);
        if (beforeTime != null) {
            statement.param("beforeTime", beforeTime.atOffset(ZoneOffset.UTC)).param("beforeId", beforeId);
        }
        if (hasSignature != null) {
            statement.param("hasSignature", hasSignature);
        }
        return statement.query(DocumentStore::mapCurrent).list();
    }

    public Version version(UUID documentId, UUID versionId) {
        return jdbc.sql("SELECT " + VERSION + " FROM document_version v WHERE v.document_id = ? AND v.id = ?")
                .params(documentId, versionId)
                .query(DocumentStore::mapVersion)
                .optional()
                .orElseThrow(ApiProblem::notFound);
    }

    public List<Version> versions(UUID documentId, Integer beforeVersion, int limit) {
        var statement = jdbc.sql("SELECT " + VERSION + """
                FROM document_version v WHERE v.document_id = :documentId
                """ + (beforeVersion == null ? "" : " AND version_no < :beforeVersion")
                + " ORDER BY version_no DESC LIMIT :limit")
                .param("documentId", documentId)
                .param("limit", limit);
        if (beforeVersion != null) {
            statement.param("beforeVersion", beforeVersion);
        }
        return statement.query(DocumentStore::mapVersion).list();
    }

    public void create(UUID documentId, UUID versionId, String name, String actor) {
        jdbc.sql("""
                INSERT INTO document (id, name, owner_id, current_version_id, next_version_no)
                VALUES (?, ?, ?, ?, 2)
                """)
                .params(documentId, name, actor, versionId)
                .update();
    }

    public void insertVersion(UUID documentId, UUID versionId, UUID parent, int number, Kind kind,
            PdfStorage.Stored stored, PdfInspection.Metadata pdf, RegisteredTemplates.Reference template, String actor) {
        jdbc.sql("""
                INSERT INTO document_version (id, document_id, version_no, parent_version_id, kind, file_key,
                    sha256, byte_length, page_count, format, has_signature, template_key, template_revision, created_by)
                VALUES (:id, :document, :number, :parent, :kind, :key,
                    :sha256, :bytes, :pages, :format, :signed, :templateKey, :templateRevision, :actor)
                """)
                .param("id", versionId)
                .param("document", documentId)
                .param("number", number)
                .param("parent", parent)
                .param("kind", kind.name())
                .param("key", stored.key())
                .param("sha256", stored.sha256())
                .param("bytes", stored.size())
                .param("pages", pdf.pageCount())
                .param("format", pdf.format().name())
                .param("signed", pdf.hasSignature())
                .param("templateKey", template == null ? null : template.key())
                .param("templateRevision", template == null ? null : template.revision())
                .param("actor", actor)
                .update();
    }

    public void advance(Current current, UUID newVersion) {
        int updated = jdbc.sql("""
                UPDATE document SET current_version_id = ?, next_version_no = next_version_no + 1
                WHERE id = ? AND current_version_id = ?
                """)
                .params(newVersion, current.id(), current.version().id())
                .update();
        if (updated != 1) {
            throw new IllegalStateException("Could not advance the locked document");
        }
    }

    private static Current mapCurrent(ResultSet row, int index) throws SQLException {
        return new Current(row.getObject("document_id", UUID.class), row.getString("name"),
                time(row, "document_created_at"), row.getInt("next_version_no"), mapVersion(row, index),
                row.getBoolean("can_edit"), row.getBoolean("can_sign"), row.getBoolean("can_verify"),
                row.getBoolean("locked"));
    }

    private static Version mapVersion(ResultSet row, int index) throws SQLException {
        var key = row.getString("template_key");
        var template = key == null ? null : new RegisteredTemplates.Reference(key, row.getString("template_revision"),
                row.getString("template_generator"));
        return new Version(row.getObject("id", UUID.class), row.getInt("version_no"),
                row.getObject("parent_version_id", UUID.class), Kind.valueOf(row.getString("kind")),
                row.getObject("file_key", UUID.class), row.getBytes("sha256"), row.getLong("byte_length"),
                row.getInt("page_count"), PdfInspection.Format.valueOf(row.getString("format")),
                row.getBoolean("has_signature"), time(row, "created_at"), row.getBoolean("integrity_issue"), template);
    }

    private static Instant time(ResultSet row, String column) throws SQLException {
        return row.getObject(column, OffsetDateTime.class).toInstant();
    }

    public enum Kind {
        ORIGINAL, EDITED, SIGNED
    }

    public record Current(UUID id, String name, Instant createdAt, int nextVersionNo, Version version, boolean canEdit,
            boolean canSign, boolean canVerify, boolean locked) {
    }

    public record Version(UUID id, int number, UUID parentId, Kind kind, UUID fileKey, byte[] sha256, long size,
            int pageCount, PdfInspection.Format format, boolean hasSignature, Instant createdAt, boolean integrityIssue,
            RegisteredTemplates.Reference template) {
    }
}
