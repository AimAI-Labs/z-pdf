package io.github.aimailabs.zpdf.signing;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import io.github.aimailabs.zpdf.api.ApiProblem;
import io.github.aimailabs.zpdf.audit.AuditLog;
import io.github.aimailabs.zpdf.documents.DocumentStore;
import io.github.aimailabs.zpdf.pdf.PdfInspection;
import io.github.aimailabs.zpdf.storage.PdfStorage;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class SigningService {
    private static final Pattern REQUEST_KEY = Pattern.compile("[A-Za-z0-9_.:-]{1,128}");
    private static final Pattern REVIEW_REFERENCE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,79}");

    private final SigningRequests requests;
    private final DocumentStore documents;
    private final PdfStorage storage;
    private final PdfInspection pdf;
    private final SigningConfiguration configuration;
    private final TransactionTemplate transactions;
    private final AuditLog audit;

    SigningService(SigningRequests requests, DocumentStore documents, PdfStorage storage, PdfInspection pdf,
            SigningConfiguration configuration, TransactionTemplate transactions, AuditLog audit) {
        this.requests = requests;
        this.documents = documents;
        this.storage = storage;
        this.pdf = pdf;
        this.configuration = configuration;
        this.transactions = transactions;
        this.audit = audit;
    }

    Created create(UUID documentId, String actor, String key, Create input, UUID traceId) throws IOException {
        var document = documents.current(documentId, actor, false);
        requireSign(document);
        if (key == null || !REQUEST_KEY.matcher(key).matches() || input == null || input.inputVersionId() == null) {
            throw ApiProblem.badRequest("A valid idempotency key and input version are required.");
        }

        var placement = normalize(input.placement());
        byte[] fingerprint = fingerprint(input.inputVersionId(), placement);
        var existing = requests.byKey(documentId, key);
        if (existing.isPresent()) {
            return replay(existing.get(), actor, fingerprint);
        }

        var gateway = configuration.activeGateway();
        if (gateway == null) {
            throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "SIGNING_DISABLED", "Signing is unavailable.");
        }

        var version = document.version();
        validateNew(document, input.inputVersionId());
        var frozen = storage.checked(version.fileKey(), version.size(), version.sha256());
        if (placement != null) {
            if (!gateway.acceptsPlacement()) {
                throw invalidPlacement();
            }
            pdf.read(frozen, documentPdf -> {
                if (placement.pageIndex() >= documentPdf.getNumberOfPages()) {
                    throw invalidPlacement();
                }
                var page = documentPdf.getPage(placement.pageIndex() + 1);
                var crop = page.getCropBox();
                var bounds = page.getMediaBox();
                var rect = placement.rect();
                if (page.getRotation() % 90 != 0 || rect.get(0) < Math.max(crop.getLeft(), bounds.getLeft())
                        || rect.get(1) < Math.max(crop.getBottom(), bounds.getBottom())
                        || rect.get(2) > Math.min(crop.getRight(), bounds.getRight())
                        || rect.get(3) > Math.min(crop.getTop(), bounds.getTop())) {
                    throw invalidPlacement();
                }
                return null;
            });
        }

        return transactions.execute(status -> {
            var locked = documents.current(documentId, actor, true);
            requireSign(locked);
            var concurrent = requests.byKey(documentId, key);
            if (concurrent.isPresent()) {
                return replay(concurrent.get(), actor, fingerprint);
            }
            validateNew(locked, input.inputVersionId());
            var created = requests.create(UUID.randomUUID(), documentId, version.id(), version.sha256(),
                    actor, key, fingerprint, gateway.key(), placement, traceId);
            audit.record(documentId, version.id(), actor, AuditLog.Action.SIGN_REQUEST, AuditLog.Result.SUCCEEDED, traceId);
            return new Created(view(created), false);
        });
    }

    List<View> recent(UUID documentId, String actor) {
        var document = documents.current(documentId, actor, false);
        return requests.recent(documentId, actor, document.canVerify()).stream().map(SigningService::view).toList();
    }

    View get(UUID documentId, UUID requestId, String actor) {
        var document = documents.current(documentId, actor, false);
        var request = requests.byId(documentId, requestId).orElseThrow(ApiProblem::notFound);
        if (!document.canVerify() && !request.actor().equals(actor)) {
            throw ApiProblem.notFound();
        }
        return view(request);
    }

    View review(UUID documentId, UUID requestId, String actor, Review evidence, UUID traceId) {
        return transactions.execute(status -> {
            var document = documents.current(documentId, actor, true);
            if (!document.canVerify()) {
                throw ApiProblem.forbidden();
            }
            var request = requests.byId(documentId, requestId).orElseThrow(ApiProblem::notFound);
            if (evidence == null || evidence.action() == null || evidence.evidenceReference() == null
                    || !REVIEW_REFERENCE.matcher(evidence.evidenceReference()).matches()) {
                throw ApiProblem.badRequest("A review action and evidence reference are required.");
            }
            if (request.state() == SigningRequests.State.SUCCEEDED || request.state() == SigningRequests.State.FAILED) {
                throw reviewConflict();
            }
            if (evidence.action() == ReviewAction.RECHECK) {
                request = requests.reschedule(request).orElseThrow(SigningService::reviewConflict);
            }
            requests.review(requestId, actor, evidence.action().name(), evidence.evidenceReference(), traceId);
            audit.record(documentId, request.versionId(), actor, AuditLog.Action.SIGN_REVIEW,
                    AuditLog.Result.UPDATED, traceId);
            return view(request);
        });
    }

    private static ApiProblem reviewConflict() {
        return new ApiProblem(HttpStatus.CONFLICT, "SIGN_REVIEW_CONFLICT",
                "The current request state does not allow this review action.");
    }

    private static void requireSign(DocumentStore.Current document) {
        if (!document.canSign()) {
            throw ApiProblem.forbidden();
        }
    }

    private static void validateNew(DocumentStore.Current document, UUID versionId) {
        if (!versionId.equals(document.version().id())) {
            throw new ApiProblem(HttpStatus.CONFLICT, "VERSION_CONFLICT", "The document has a newer version.")
                    .with("currentVersionId", document.version().id());
        }
        if (document.locked()) {
            throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_LOCKED", "A signing request is already active.");
        }
        var version = document.version();
        if (version.integrityIssue()) {
            throw ApiProblem.unavailable();
        }
        if (version.hasSignature() || version.format() == PdfInspection.Format.XFA
                || version.format() == PdfInspection.Format.HYBRID_XFA) {
            throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_READ_ONLY", "This version cannot be signed.");
        }
    }

    private static Created replay(SigningRequests.Request request, String actor, byte[] fingerprint) {
        if (!actor.equals(request.actor()) || !MessageDigest.isEqual(request.fingerprint(), fingerprint)) {
            throw new ApiProblem(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT", "The request key is already in use.");
        }
        return new Created(view(request), true);
    }

    private static SigningGateway.Placement normalize(PlacementInput placement) {
        if (placement == null) {
            return null;
        }
        var coordinates = placement.rect();
        if (placement.pageIndex() == null || placement.pageIndex() < 0 || coordinates == null || coordinates.size() != 4
                || coordinates.stream().anyMatch(value -> value == null || !Double.isFinite(value))) {
            throw invalidPlacement();
        }
        if (coordinates.get(0) >= coordinates.get(2) || coordinates.get(1) >= coordinates.get(3)) {
            throw invalidPlacement();
        }
        return new SigningGateway.Placement(placement.pageIndex(),
                coordinates.stream().map(value -> value == 0.0 ? 0.0 : value).toList());
    }

    private static ApiProblem invalidPlacement() {
        return new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_SIGN_PLACEMENT",
                "The signature placement is invalid or unavailable.");
    }

    private static byte[] fingerprint(UUID version, SigningGateway.Placement placement) {
        var bytes = ByteBuffer.allocate(placement == null ? 16 : 52);
        bytes.putLong(version.getMostSignificantBits()).putLong(version.getLeastSignificantBits());
        if (placement != null) {
            bytes.putInt(placement.pageIndex());
            placement.rect().forEach(bytes::putDouble);
        }
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes.array());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static View view(SigningRequests.Request request) {
        return new View(request.id(), request.versionId(), request.state(), request.resultVersionId(),
                request.code(), request.traceId(), request.createdAt());
    }

    public record Create(UUID inputVersionId, PlacementInput placement) {
    }

    public record PlacementInput(Integer pageIndex, List<Double> rect) {
    }

    public enum ReviewAction {
        RECHECK, KEEP_FROZEN
    }

    public record Review(ReviewAction action, String evidenceReference) {
    }

    public record View(UUID requestId, UUID inputVersionId, SigningRequests.State state, UUID resultVersionId,
            String code, UUID traceId, java.time.Instant createdAt) {
    }

    record Created(View view, boolean replay) {
    }
}
