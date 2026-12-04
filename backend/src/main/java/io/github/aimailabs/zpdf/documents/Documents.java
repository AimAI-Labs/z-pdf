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
import io.github.aimailabs.zpdf.storage.PdfStorage;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class Documents {
    private final DocumentStore store;
    private final PdfStorage storage;
    private final PdfInspection pdf;
    private final AuditLog audit;
    private final TransactionTemplate transactions;
    private final WorkbenchProperties properties;

    public Documents(DocumentStore store, PdfStorage storage, PdfInspection pdf, AuditLog audit,
            TransactionTemplate transactions, WorkbenchProperties properties) {
        this.store = store;
        this.storage = storage;
        this.pdf = pdf;
        this.audit = audit;
        this.transactions = transactions;
        this.properties = properties;
    }

    public DocumentView upload(String actor, String name, InputStream input, UUID traceId) throws IOException {
        if (!properties.features().writeEnabled()) {
            throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "WRITE_DISABLED", "Document writes are disabled.");
        }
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
        return new CursorPage<>(page.stream().map(Documents::view).toList(), next);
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
        return new Content(storage.readable(version.fileKey(), version.size()), version.size(), document.name());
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

    private static DocumentView view(DocumentStore.Current document) {
        var version = view(document.version());
        return new DocumentView(document.id(), version.versionId(), document.name(), document.createdAt(),
                version.format(), version, new Capabilities(true, false, false, document.canVerify()));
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

    public record Capabilities(boolean canRead, boolean canEdit, boolean canSign, boolean canVerify) {
    }

    public record Content(Path path, long length, String name) {
    }
}
