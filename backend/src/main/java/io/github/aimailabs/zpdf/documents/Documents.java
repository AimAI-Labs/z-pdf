package io.github.aimailabs.zpdf.documents;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import io.github.aimailabs.zpdf.api.ApiProblem;
import io.github.aimailabs.zpdf.audit.AuditLog;
import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.github.aimailabs.zpdf.pdf.PdfInspection;
import io.github.aimailabs.zpdf.pdf.PdfFields;
import io.github.aimailabs.zpdf.signing.SigningConfiguration;
import io.github.aimailabs.zpdf.storage.PdfStorage;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class Documents {
    private final DocumentStore store;
    private final PdfStorage storage;
    private final PdfInspection pdf;
    private final PdfFields pdfFields;
    private final AuditLog audit;
    private final TransactionTemplate transactions;
    private final WorkbenchProperties properties;
    private final SigningConfiguration signing;

    public Documents(DocumentStore store, PdfStorage storage, PdfInspection pdf, PdfFields pdfFields, AuditLog audit,
            TransactionTemplate transactions, WorkbenchProperties properties, SigningConfiguration signing) {
        this.store = store;
        this.storage = storage;
        this.pdf = pdf;
        this.pdfFields = pdfFields;
        this.audit = audit;
        this.transactions = transactions;
        this.properties = properties;
        this.signing = signing;
    }

    public DocumentView upload(String actor, String name, InputStream input, UUID traceId) throws IOException {
        requireWrites();
        try (PdfStorage.Staged staged = storage.stage()) {
            try (var output = staged.open()) {
                if (input.transferTo(output) == 0) {
                    throw PdfInspection.invalid();
                }
            }
            PdfInspection.Metadata metadata = pdf.inspect(staged.path());
            PdfStorage.Stored stored = staged.publish();
            UUID id = UUID.randomUUID();
            UUID versionId = UUID.randomUUID();
            return transactions.execute(status -> {
                store.create(id, versionId, displayName(name), actor);
                store.insertVersion(id, versionId, null, 1, DocumentStore.Kind.ORIGINAL, stored, metadata, actor);
                audit.record(id, versionId, actor, AuditLog.Action.IMPORT, AuditLog.Result.SUCCEEDED, traceId);
                return get(id, actor);
            });
        }
    }

    public CursorPage<DocumentView> list(String actor, String cursor, int limit, SignatureFilter status) {
        checkLimit(limit);
        TimeCursor position = cursor == null ? null : decodeTime(cursor);
        var items = store.list(actor, position == null ? null : position.time(), position == null ? null : position.id(),
                status == null ? null : status == SignatureFilter.WITH_SIGNATURE, limit + 1);
        var page = items.subList(0, Math.min(items.size(), limit));
        String next = null;
        if (items.size() > limit) {
            var last = page.getLast();
            next = encode(last.createdAt() + "/" + last.id());
        }
        return new CursorPage<>(page.stream().map(this::view).toList(), next);
    }

    public DocumentView get(UUID documentId, String actor) {
        return view(store.current(documentId, actor, false));
    }

    public CursorPage<VersionView> versions(UUID documentId, String actor, String cursor, int limit) {
        checkLimit(limit);
        store.current(documentId, actor, false);
        Integer before = null;
        if (cursor != null) {
            try {
                before = Integer.parseInt(decode(cursor));
                if (before < 1) {
                    throw new IllegalArgumentException();
                }
            } catch (IllegalArgumentException e) {
                throw ApiProblem.badRequest("The version cursor is invalid.");
            }
        }
        var items = store.versions(documentId, before, limit + 1);
        var page = items.subList(0, Math.min(items.size(), limit));
        String next = items.size() > limit ? encode(Integer.toString(page.getLast().number())) : null;
        return new CursorPage<>(page.stream().map(Documents::view).toList(), next);
    }

    public Content content(UUID documentId, UUID versionId, String actor) throws IOException {
        var document = store.current(documentId, actor, false);
        var version = store.version(documentId, versionId);
        if (version.integrityIssue()) {
            throw ApiProblem.unavailable();
        }
        return new Content(storage.readable(version.fileKey(), version.size()), version.size(), document.name());
    }

    public PdfFields.View fields(UUID documentId, UUID versionId, String actor) throws IOException {
        var current = store.current(documentId, actor, false);
        var version = store.version(documentId, versionId);
        if (version.integrityIssue()) {
            throw ApiProblem.unavailable();
        }
        String reason = readOnlyReason(current, version);
        if (version.format() != PdfInspection.Format.ACROFORM) {
            return new PdfFields.View(documentId, versionId, false, reason, List.of(), List.of());
        }
        Path path = storage.checked(version.fileKey(), version.size(), version.sha256());
        var fields = pdfFields.read(path, reason == null);
        if (reason == null && fields.stream().allMatch(PdfFields.Field::readOnly)) {
            reason = "NO_SUPPORTED_FIELDS";
        }
        List<String> warnings = fields.stream().anyMatch(field -> field.kind() == PdfFields.Kind.UNSUPPORTED)
                ? List.of("UNSUPPORTED_FIELDS") : List.of();
        return new PdfFields.View(documentId, versionId, reason == null, reason, fields, warnings);
    }

    public VersionView save(UUID documentId, String actor, Save request, UUID traceId) throws IOException {
        var current = store.current(documentId, actor, false);
        if (request == null || request.baseVersionId() == null) {
            throw ApiProblem.badRequest("A base version is required.");
        }
        checkSave(current, request.baseVersionId());
        var base = current.version();
        Path path = storage.checked(base.fileKey(), base.size(), base.sha256());
        try (var staged = storage.stage()) {
            java.util.Map<String, Object> expected;
            try (var output = staged.open()) {
                expected = pdfFields.save(path, output, request.changes());
            }
            var metadata = pdf.inspect(staged.path());
            if (metadata.hasSignature() || metadata.format() != base.format() || metadata.pageCount() != base.pageCount()) {
                throw PdfInspection.invalid();
            }
            pdfFields.confirm(staged.path(), expected);
            var stored = staged.publish();
            return transactions.execute(status -> {
                var locked = store.current(documentId, actor, true);
                checkSave(locked, request.baseVersionId());
                UUID versionId = UUID.randomUUID();
                store.insertVersion(documentId, versionId, base.id(), locked.nextVersionNo(),
                        DocumentStore.Kind.EDITED, stored, metadata, actor);
                store.advance(locked, versionId);
                audit.record(documentId, versionId, actor, AuditLog.Action.EDIT, AuditLog.Result.SUCCEEDED, traceId);
                return view(store.version(documentId, versionId));
            });
        }
    }

    private void requireWrites() {
        if (!properties.features().writeEnabled()) {
            throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "WRITE_DISABLED", "Document writes are disabled.");
        }
    }

    private void checkSave(DocumentStore.Current current, UUID baseVersionId) {
        if (!current.canEdit()) {
            throw ApiProblem.forbidden();
        }
        requireWrites();
        if (!baseVersionId.equals(current.version().id())) {
            throw new ApiProblem(HttpStatus.CONFLICT, "VERSION_CONFLICT", "The document has a newer version.")
                    .with("currentVersionId", current.version().id());
        }
        if (current.locked()) {
            throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_LOCKED", "A signing request has frozen this document.");
        }
        if (current.version().integrityIssue()) {
            throw ApiProblem.unavailable();
        }
        if (current.version().hasSignature() || current.version().format() != PdfInspection.Format.ACROFORM) {
            throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_READ_ONLY", "This version cannot be edited.");
        }
    }

    private String readOnlyReason(DocumentStore.Current current, DocumentStore.Version version) {
        if (version.integrityIssue()) {
            return "DEPENDENCY_UNAVAILABLE";
        }
        if (!version.id().equals(current.version().id())) {
            return "HISTORICAL_VERSION";
        }
        if (version.hasSignature()) {
            return "SIGNATURE_PRESENT";
        }
        if (version.format() == PdfInspection.Format.XFA || version.format() == PdfInspection.Format.HYBRID_XFA) {
            return "XFA_VIEW_ONLY";
        }
        if (version.format() == PdfInspection.Format.PLAIN) {
            return "PREVIEW_ONLY";
        }
        if (!current.canEdit()) {
            return "FORBIDDEN";
        }
        if (!properties.features().writeEnabled()) {
            return "WRITE_DISABLED";
        }
        return current.locked() ? "DOCUMENT_LOCKED" : null;
    }

    private static void checkLimit(int limit) {
        if (limit < 1 || limit > 100) {
            throw ApiProblem.badRequest("The page size must be between 1 and 100.");
        }
    }

    private static String displayName(String name) {
        if (name == null) {
            return "report.pdf";
        }
        String filename = name.replace('\\', '/');
        filename = filename.substring(filename.lastIndexOf('/') + 1);
        StringBuilder clean = new StringBuilder();
        filename.codePoints()
                .filter(point -> !Character.isISOControl(point) && Character.getType(point) != Character.FORMAT)
                .limit(240)
                .forEach(clean::appendCodePoint);
        String result = clean.toString().strip();
        return result.isEmpty() ? "report.pdf" : result;
    }

    private static TimeCursor decodeTime(String cursor) {
        try {
            String[] parts = decode(cursor).split("/", -1);
            if (parts.length != 2) {
                throw new IllegalArgumentException();
            }
            return new TimeCursor(Instant.parse(parts[0]), UUID.fromString(parts[1]));
        } catch (IllegalArgumentException | java.time.DateTimeException e) {
            throw ApiProblem.badRequest("The document cursor is invalid.");
        }
    }

    private static String decode(String value) {
        if (value.length() > 100) {
            throw new IllegalArgumentException();
        }
        return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.US_ASCII);
    }

    private static String encode(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.US_ASCII));
    }

    private static VersionView view(DocumentStore.Version version) {
        return new VersionView(version.id(), version.number(), version.parentId(), version.kind(), version.format(),
                version.hasSignature(), version.pageCount(), version.size(), version.createdAt());
    }

    private DocumentView view(DocumentStore.Current document) {
        var version = view(document.version());
        boolean canSign = document.canSign() && !document.locked() && !document.version().integrityIssue() && !version.hasSignature()
                && (version.format() == PdfInspection.Format.ACROFORM || version.format() == PdfInspection.Format.PLAIN)
                && signing.activeGateway() != null;
        return new DocumentView(document.id(), version.versionId(), document.name(), document.createdAt(),
                version.format(), version, new Capabilities(true, readOnlyReason(document, document.version()) == null,
                        canSign, document.canVerify()));
    }

    private record TimeCursor(Instant time, UUID id) {
    }

    public enum SignatureFilter {
        WITH_SIGNATURE, WITHOUT_SIGNATURE
    }

    public record CursorPage<T>(List<T> items, String nextCursor) {
    }

    public record DocumentView(UUID documentId, UUID versionId, String name, Instant createdAt,
            PdfInspection.Format format, VersionView currentVersion, Capabilities capabilities) {
    }

    public record VersionView(UUID versionId, int versionNo, UUID parentVersionId, DocumentStore.Kind kind,
            PdfInspection.Format format, boolean hasSignature, int pageCount, long byteLength, Instant createdAt) {
    }

    public record Save(UUID baseVersionId, List<PdfFields.Change> changes) {
    }

    public record Capabilities(boolean canRead, boolean canEdit, boolean canSign, boolean canVerify) {
    }

    public record Content(Path path, long length, String name) {
    }
}
