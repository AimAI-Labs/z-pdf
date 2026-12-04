package io.github.aimailabs.zpdf.signing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import io.github.aimailabs.zpdf.api.ApiProblem;
import io.github.aimailabs.zpdf.audit.AuditLog;
import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.github.aimailabs.zpdf.documents.DocumentStore;
import io.github.aimailabs.zpdf.pdf.PdfInspection;
import io.github.aimailabs.zpdf.signing.SigningRequests.Request;
import io.github.aimailabs.zpdf.signing.SigningRequests.State;
import io.github.aimailabs.zpdf.storage.PdfStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class SigningWorker {
    private static final Logger log = LoggerFactory.getLogger(SigningWorker.class);
    private static final Duration LEASE = Duration.ofMinutes(2);
    private static final Duration LOOKUP_WINDOW = Duration.ofHours(24);
    private static final Pattern PROVIDER_REFERENCE = Pattern.compile("[A-Za-z0-9_./:-]{1,200}");

    private final SigningRequests requests;
    private final SigningConfiguration configuration;
    private final DocumentStore documents;
    private final PdfStorage storage;
    private final PdfInspection pdf;
    private final TransactionTemplate transactions;
    private final AuditLog audit;
    private final WorkbenchProperties properties;

    SigningWorker(SigningRequests requests, SigningConfiguration configuration, DocumentStore documents,
            PdfStorage storage, PdfInspection pdf, TransactionTemplate transactions, AuditLog audit,
            WorkbenchProperties properties) {
        this.requests = requests;
        this.configuration = configuration;
        this.documents = documents;
        this.storage = storage;
        this.pdf = pdf;
        this.transactions = transactions;
        this.audit = audit;
        this.properties = properties;
    }

    @Scheduled(fixedDelay = 2000)
    void processNext() {
        var active = configuration.activeGateway();
        Instant now = Instant.now();
        Request request = null;
        try {
            request = transactions.execute(status ->
                    requests.claim(active == null ? null : active.key(), now, now.plus(LEASE)).orElse(null));
            if (request == null) {
                return;
            }

            switch (request.state()) {
                case REQUESTED -> dispatch(request, active);
                case DISPATCHING -> retry(request, State.UNKNOWN, "SIGN_OUTCOME_UNKNOWN");
                case PENDING, UNKNOWN -> lookup(request);
                case VERIFYING -> verify(request);
                default -> throw new IllegalStateException("The signing job claimed a closed request");
            }
        } catch (RuntimeException e) {
            log.warn("Signing operation interrupted traceId={} type={}", request == null ? null : request.traceId(),
                    e.getClass().getSimpleName());
        }
    }

    private void dispatch(Request request, SigningGateway gateway) {
        if (gateway == null || !gateway.key().equals(request.providerKey())) {
            return;
        }
        Path input;
        try {
            input = frozen(request, documents.version(request.documentId(), request.versionId()));
        } catch (IOException e) {
            transition(request, State.FAILED, null, "SIGN_INPUT_UNAVAILABLE", null, null, null);
            return;
        }

        var sending = transition(request, State.DISPATCHING, null, null, null, null, Instant.now().plus(LEASE));
        if (sending.isEmpty()) {
            return;
        }
        Request claimed = sending.get();
        SigningGateway.Outcome outcome;
        try {
            outcome = gateway.dispatch(claimed.input(), input);
        } catch (IOException | RuntimeException e) {
            retry(claimed, State.UNKNOWN, "SIGN_OUTCOME_UNKNOWN");
            return;
        }
        apply(claimed, outcome);
    }

    private void lookup(Request request) {
        var gateway = configuration.gateway(request.providerKey());
        if (gateway == null) {
            retry(request, request.state(), "SIGN_PROVIDER_UNAVAILABLE");
            return;
        }
        SigningGateway.Outcome outcome;
        try {
            outcome = gateway.lookup(request.input(), request.providerReference());
        } catch (IOException | RuntimeException e) {
            retry(request, State.UNKNOWN, "SIGN_OUTCOME_UNKNOWN");
            return;
        }
        apply(request, outcome);
    }

    private void apply(Request request, SigningGateway.Outcome outcome) {
        if (outcome instanceof SigningGateway.NotExecuted notExecuted) {
            if (!referenceMatches(request, notExecuted.providerReference())) {
                retry(request, State.UNKNOWN, "SIGN_OUTCOME_UNKNOWN");
                return;
            }
            transition(request, State.FAILED, reference(request, notExecuted.providerReference()),
                    "SIGN_CONFIRMED_NOT_EXECUTED", null, null, null);
        } else if (outcome instanceof SigningGateway.Pending pending) {
            if (!referenceMatches(request, pending.providerReference())) {
                retry(request, State.UNKNOWN, "SIGN_OUTCOME_UNKNOWN");
                return;
            }
            schedule(request, State.PENDING, reference(request, pending.providerReference()), "SIGN_PENDING");
        } else if (outcome instanceof SigningGateway.Returned returned) {
            receive(request, returned);
        } else {
            retry(request, State.UNKNOWN, "SIGN_OUTCOME_UNKNOWN");
        }
    }

    private void receive(Request request, SigningGateway.Returned returned) {
        if (!request.id().equals(returned.requestId()) || !request.versionId().equals(returned.versionId())
                || !request.input().inputSha256().equals(returned.inputSha256()) || returned.content() == null
                || !referenceMatches(request, returned.providerReference())) {
            quarantine(request, request.providerReference(), null, "SIGN_RESULT_MISMATCH");
            return;
        }

        String reference = reference(request, returned.providerReference());
        try (var staged = storage.stage()) {
            try (var input = returned.content().open(); var output = staged.open()) {
                if (input == null || input.transferTo(output) == 0) {
                    quarantine(request, reference, null, "SIGN_RESULT_INVALID");
                    return;
                }
            }
            var candidate = staged.isolate();
            transition(request, State.VERIFYING, reference, null, candidate, Instant.now(), null);
        } catch (PdfStorage.LimitExceeded e) {
            quarantine(request, reference, null, "SIGN_RESULT_TOO_LARGE");
        } catch (IOException e) {
            schedule(request, State.UNKNOWN, reference, "SIGN_RESULT_UNAVAILABLE");
        }
    }

    private void verify(Request request) {
        if (!properties.features().writeEnabled()) {
            retry(request, State.VERIFYING, "SIGN_PUBLICATION_PAUSED");
            return;
        }
        var verifier = configuration.verifier(request.providerKey());
        if (verifier == null) {
            retry(request, State.VERIFYING, "SIGN_VERIFIER_UNAVAILABLE");
            return;
        }
        try {
            var base = documents.version(request.documentId(), request.versionId());
            var original = frozen(request, base);
            if (request.candidate() == null) {
                quarantine(request, request.providerReference(), null, "SIGN_RESULT_INVALID");
                return;
            }
            var result = storage.quarantined(request.candidate());
            var verdict = verifier.verify(request.input(), request.providerReference(), original, result);
            if (verdict == SigningVerifier.Verdict.REJECTED) {
                quarantine(request, request.providerReference(), request.candidate(), "SIGN_VERIFICATION_FAILED");
                return;
            }
            if (verdict != SigningVerifier.Verdict.PASSED) {
                retry(request, State.VERIFYING, "SIGN_VERIFIER_UNAVAILABLE");
                return;
            }
            var pdfMetadata = pdf.inspect(result);
            boolean compatibleFormat = pdfMetadata.format() == base.format()
                    || (base.format() == PdfInspection.Format.PLAIN && pdfMetadata.format() == PdfInspection.Format.ACROFORM);
            if (!pdfMetadata.hasSignature() || pdfMetadata.pageCount() != base.pageCount() || !compatibleFormat) {
                quarantine(request, request.providerReference(), request.candidate(), "SIGN_RESULT_INVALID");
                return;
            }

            try (var staged = storage.stage()) {
                try (var input = Files.newInputStream(result); var output = staged.open()) {
                    input.transferTo(output);
                }
                var stored = staged.publish();
                if (!MessageDigest.isEqual(stored.sha256(), request.candidate().sha256())) {
                    quarantine(request, request.providerReference(), request.candidate(), "SIGN_RESULT_MISMATCH");
                    return;
                }
                publish(request, stored, pdfMetadata);
            }
        } catch (ApiProblem e) {
            if (e.detail().getStatus() == 422) {
                quarantine(request, request.providerReference(), request.candidate(), "SIGN_RESULT_INVALID");
            } else {
                retry(request, State.VERIFYING, "SIGN_VERIFICATION_PENDING");
            }
        } catch (IOException e) {
            retry(request, State.VERIFYING, "SIGN_RESULT_UNAVAILABLE");
        } catch (RuntimeException e) {
            retry(request, State.VERIFYING, "SIGN_VERIFICATION_PENDING");
        }
    }

    private void publish(Request request, PdfStorage.Stored stored, PdfInspection.Metadata metadata) {
        var published = transactions.execute(status -> {
            var current = documents.lockedSigningDocument(request.documentId());
            if (!current.version().id().equals(request.versionId())) {
                throw new IllegalStateException("The frozen version was changed");
            }
            UUID versionId = UUID.randomUUID();
            documents.insertVersion(current.id(), versionId, current.version().id(), current.nextVersionNo(),
                    DocumentStore.Kind.SIGNED, stored, metadata, current.version().template(), request.actor());
            var updated = requests.update(request, State.SUCCEEDED, request.providerReference(), null, null,
                    versionId, null, null);
            if (updated.isEmpty()) {
                status.setRollbackOnly();
                return false;
            }
            documents.advance(current, versionId);
            audit.record(current.id(), versionId, request.actor(), AuditLog.Action.SIGN_TRANSITION,
                    AuditLog.Result.SUCCEEDED, request.traceId());
            return true;
        });
        if (!Boolean.TRUE.equals(published)) {
            log.warn("Stale signing result ignored traceId={}", request.traceId());
        }
    }

    private void quarantine(Request request, String reference, PdfStorage.Stored candidate, String code) {
        if (transition(request, State.QUARANTINED, reference, code, candidate, null, null).isPresent()) {
            log.warn("Signing result quarantined traceId={} code={}", request.traceId(), code);
        }
    }

    private void retry(Request request, State next, String code) {
        schedule(request, next, request.providerReference(), code);
    }

    private void schedule(Request request, State next, String reference, String code) {
        var now = Instant.now();
        long seconds = Math.min(300, 2L << Math.min(8, request.stateVersion() / 2));
        Instant nextCheck = now.isBefore(request.createdAt().plus(LOOKUP_WINDOW)) ? now.plusSeconds(seconds) : null;
        var changed = transition(request, next, reference, nextCheck == null ? "SIGN_REVIEW_REQUIRED" : code,
                request.candidate(), nextCheck, null);
        if (changed.isPresent() && nextCheck == null) {
            log.warn("Signing request needs manual review traceId={}", request.traceId());
        }
    }

    private Optional<Request> transition(Request request, State next, String providerRef, String code,
            PdfStorage.Stored candidate, Instant nextCheck, Instant claimedUntil) {
        return transactions.execute(status -> {
            documents.lockForSigningWorker(request.documentId());
            var updated = requests.update(request, next, providerRef, code, candidate, null, nextCheck, claimedUntil);
            updated.ifPresent(changed -> audit.record(changed.documentId(), changed.versionId(), changed.actor(),
                    AuditLog.Action.SIGN_TRANSITION, AuditLog.Result.UPDATED, changed.traceId()));
            return updated;
        });
    }

    private Path frozen(Request request, DocumentStore.Version version) throws IOException {
        if (!MessageDigest.isEqual(version.sha256(), request.inputSha256())) {
            throw new IOException("Frozen input hash mismatch");
        }
        return storage.checked(version.fileKey(), version.size(), request.inputSha256());
    }

    private static boolean referenceMatches(Request request, String reference) {
        return reference == null || (PROVIDER_REFERENCE.matcher(reference).matches()
                && (request.providerReference() == null || request.providerReference().equals(reference)));
    }

    private static String reference(Request request, String returned) {
        return returned == null ? request.providerReference() : returned;
    }
}
