package io.github.aimailabs.zpdf.signing;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.github.aimailabs.zpdf.error.ApiProblem;
import io.github.aimailabs.zpdf.pdf.PdfInspection;
import io.github.aimailabs.zpdf.pdf.PdfSignatureLocator;
import io.github.aimailabs.zpdf.pdf.PdfTempWorkspace;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 无状态同步签章与独立验签编排服务。
 */
@Service
public class SigningService {
    private static final Logger log = LoggerFactory.getLogger(SigningService.class);

    private final SigningConfiguration configuration;
    private final PdfInspection pdf;
    private final LocalPdfSignatureVerifier localVerifier;

    SigningService(SigningConfiguration configuration, PdfInspection pdf,
            LocalPdfSignatureVerifier localVerifier) {
        this.configuration = configuration;
        this.pdf = pdf;
        this.localVerifier = localVerifier;
    }

    public Capabilities capabilities() {
        var gateway = configuration.activeGateway();
        return new Capabilities(gateway != null, gateway != null && gateway.acceptsPlacement());
    }

    public boolean canSign(PdfInspection.Metadata metadata) {
        return configuration.activeGateway() != null
                && !metadata.hasSignature()
                && (metadata.format() == PdfInspection.Format.ACROFORM
                        || metadata.format() == PdfInspection.Format.PLAIN);
    }

    public boolean canPlaceSignature(PdfInspection.Metadata metadata) {
        var gateway = configuration.activeGateway();
        return gateway != null && gateway.acceptsPlacement() && canSign(metadata);
    }

    public SignResult sign(PdfTempWorkspace.Captured source, PdfInspection.Metadata metadata,
            PdfTempWorkspace.TempFile output, PlacementInput placementInput, UUID traceId) throws IOException {
        var gateway = configuration.activeGateway();
        if (gateway == null) {
            log.warn("pdf_sign result=REJECTED reason=SIGNING_DISABLED traceId={}", traceId);
            throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "SIGNING_DISABLED", "Signing is unavailable.");
        }
        var verifier = configuration.verifier(gateway.key());
        if (verifier == null) {
            log.warn("pdf_sign result=REJECTED reason=VERIFIER_NOT_CONFIGURED traceId={} provider={}", traceId,
                    gateway.key());
            throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "SIGNING_DISABLED", "Signing verifier is unavailable.");
        }
        if (metadata.hasSignature() || metadata.format() == PdfInspection.Format.XFA
                || metadata.format() == PdfInspection.Format.HYBRID_XFA) {
            log.warn("pdf_sign result=REJECTED reason=DOCUMENT_READ_ONLY traceId={} format={} hasSignature={}",
                    traceId, metadata.format(), metadata.hasSignature());
            throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_READ_ONLY", "This PDF cannot be signed.");
        }

        SigningGateway.Placement placement = normalizePlacement(placementInput);
        if (placement != null) {
            if (!gateway.acceptsPlacement()) {
                throw invalidPlacement("gateway_rejects_placement");
            }
            validatePlacementBounds(source, placement);
        }

        UUID requestId = UUID.randomUUID();
        var input = new SigningGateway.Input(requestId, source.sha256(), placement);
        log.info("pdf_sign step=DISPATCH traceId={} provider={} providerRef={} placement={} pageIndex={} pages={}",
                traceId, gateway.key(), requestId, placement != null, placement == null ? null : placement.pageIndex(),
                metadata.pageCount());
        SigningGateway.Outcome outcome;
        try {
            outcome = gateway.sign(input, source.path());
        } catch (IOException | RuntimeException e) {
            log.warn("Signing dispatch failed traceId={} provider={} providerRef={} type={}", traceId, gateway.key(),
                    requestId, e.getClass().getSimpleName());
            log.debug("Signing dispatch failure detail", e);
            throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "SIGN_PROVIDER_UNAVAILABLE",
                    "The signing platform is temporarily unavailable.");
        }

        switch (outcome) {
            case SigningGateway.NotExecuted ignored -> {
                log.warn("pdf_sign result=REJECTED reason=SIGN_NOT_EXECUTED traceId={} provider={} providerRef={}",
                        traceId, gateway.key(), requestId);
                throw new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT,
                        "SIGN_NOT_EXECUTED", "The signing platform confirmed that signing was not executed.");
            }
            case SigningGateway.Unavailable ignored -> {
                log.warn("pdf_sign result=REJECTED reason=PROVIDER_UNAVAILABLE traceId={} provider={} providerRef={}",
                        traceId, gateway.key(), requestId);
                throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "SIGN_PROVIDER_UNAVAILABLE",
                        "The signing platform is temporarily unavailable.");
            }
            case SigningGateway.Unknown ignored -> {
                log.warn("pdf_sign result=UNKNOWN reason=OUTCOME_UNCONFIRMED traceId={} provider={} providerRef={}",
                        traceId, gateway.key(), requestId);
                throw new ApiProblem(HttpStatus.BAD_GATEWAY,
                        "SIGN_OUTCOME_UNKNOWN", "The signing outcome could not be confirmed.");
            }
            case SigningGateway.Signed signed -> {
                if (signed.content() == null) {
                    log.warn("pdf_sign result=INVALID reason=MISSING_CONTENT traceId={} provider={} providerRef={}",
                            traceId, gateway.key(), requestId);
                    throw new ApiProblem(HttpStatus.BAD_GATEWAY, "SIGN_RESULT_INVALID",
                            "The signed PDF content is missing.");
                }
                PdfTempWorkspace.Captured result;
                try (InputStream stream = signed.content().open()) {
                    if (stream == null) {
                        log.warn("pdf_sign result=INVALID reason=MISSING_STREAM traceId={} provider={} providerRef={}",
                                traceId, gateway.key(), requestId);
                        throw new ApiProblem(HttpStatus.BAD_GATEWAY, "SIGN_RESULT_INVALID",
                                "The signed PDF stream is unavailable.");
                    }
                    result = output.capture(stream);
                } catch (PdfTempWorkspace.LimitExceeded e) {
                    log.warn("pdf_sign result=INVALID reason=SIGN_RESULT_TOO_LARGE traceId={} provider={} providerRef={}",
                            traceId, gateway.key(), requestId);
                    throw new ApiProblem(HttpStatus.BAD_GATEWAY, "SIGN_RESULT_TOO_LARGE",
                            "The signed PDF exceeds the allowed size limit.");
                } catch (ApiProblem e) {
                    log.warn("pdf_sign result=INVALID reason=UNREADABLE_RESULT traceId={} provider={} providerRef={}",
                            traceId, gateway.key(), requestId);
                    throw new ApiProblem(HttpStatus.BAD_GATEWAY, "SIGN_RESULT_INVALID",
                            "The signed PDF could not be read.");
                }

                PdfInspection.Metadata signedMetadata;
                try {
                    signedMetadata = pdf.inspect(result.path());
                } catch (ApiProblem e) {
                    log.warn("pdf_sign result=INVALID reason=STRUCTURE_REJECTED traceId={} provider={} providerRef={}",
                            traceId, gateway.key(), requestId);
                    throw new ApiProblem(HttpStatus.BAD_GATEWAY, "SIGN_RESULT_INVALID",
                            "The signed PDF failed structural inspection.");
                }
                if (!signedMetadata.hasSignature() || signedMetadata.pageCount() != metadata.pageCount()) {
                    log.warn("pdf_sign result=INVALID reason=POST_CHECK_FAILED traceId={} provider={} providerRef={} "
                            + "hasSignature={} expectedPages={} actualPages={}",
                            traceId, gateway.key(), requestId, signedMetadata.hasSignature(), metadata.pageCount(),
                            signedMetadata.pageCount());
                    throw new ApiProblem(HttpStatus.BAD_GATEWAY, "SIGN_RESULT_INVALID",
                            "The signed PDF does not contain a valid signature or changed page count.");
                }

                SigningVerifier.Verdict verdict;
                try {
                    verdict = verifier.verifySigned(input, signed.providerReference(), source.path(), result.path());
                } catch (IOException | RuntimeException e) {
                    log.warn("Signing verification error traceId={} provider={} providerRef={} type={}", traceId,
                            gateway.key(), requestId, e.getClass().getSimpleName());
                    log.debug("Signing verification failure detail", e);
                    throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "SIGN_VERIFIER_UNAVAILABLE",
                            "The designated signature verifier is temporarily unavailable.");
                }
                if (verdict == SigningVerifier.Verdict.UNAVAILABLE) {
                    log.warn("pdf_sign result=REJECTED reason=VERIFIER_UNAVAILABLE traceId={} provider={} providerRef={}",
                            traceId, gateway.key(), requestId);
                    throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "SIGN_VERIFIER_UNAVAILABLE",
                            "The designated signature verifier is temporarily unavailable.");
                }
                if (verdict != SigningVerifier.Verdict.PASSED) {
                    log.warn("pdf_sign result=REJECTED reason=VERIFICATION_FAILED verdict={} traceId={} provider={} "
                            + "providerRef={}", verdict, traceId, gateway.key(), requestId);
                    throw new ApiProblem(HttpStatus.BAD_GATEWAY, "SIGN_VERIFICATION_FAILED",
                            "The signed PDF did not pass signature verification.");
                }

                log.info("pdf_sign result=VERIFIED traceId={} provider={} providerRef={} pages={} bytes={}", traceId,
                        gateway.key(), requestId, signedMetadata.pageCount(), result.size());
                return new SignResult(result, signedMetadata.pageCount());
            }
        }
    }

    public VerifyResult verify(PdfTempWorkspace.Captured source, PdfInspection.Metadata metadata, UUID traceId) {
        Instant checkedAt = Instant.now();
        if (!metadata.hasSignature()) {
            log.debug("pdf_verify mode=NONE result=UNSIGNED traceId={} pages={}", traceId, metadata.pageCount());
            return new VerifyResult(source.sha256(), metadata.pageCount(), false, VerificationState.UNSIGNED,
                    VerificationMode.NONE, List.of(), checkedAt);
        }

        var verifier = configuration.activeVerifier();
        if (verifier == null) {
            var local = localVerifier.verify(source.path());
            log.info("pdf_verify mode=LOCAL result={} signatures={} traceId={}",
                    local.state(), local.signatures().size(), traceId);
            return new VerifyResult(source.sha256(), metadata.pageCount(), true, local.state(),
                    VerificationMode.LOCAL, local.signatures(), checkedAt);
        }

        List<SignatureDetail> details = localVerifier.inspectDetailsSafely(source.path());
        try {
            var verdict = verifier.verifyStandalone(source.path());
            VerificationState state = switch (verdict) {
                case PASSED -> VerificationState.VERIFIED;
                case REJECTED -> VerificationState.REJECTED;
                case UNAVAILABLE -> VerificationState.VERIFIER_UNAVAILABLE;
            };
            if (state == VerificationState.REJECTED) {
                log.warn("pdf_verify mode=EXTERNAL result=REJECTED traceId={} verifier={}", traceId,
                        verifier.gatewayKey());
            }
            return new VerifyResult(source.sha256(), metadata.pageCount(), true, state,
                    VerificationMode.EXTERNAL, details, checkedAt);
        } catch (IOException | RuntimeException e) {
            log.warn("Standalone verification error traceId={} type={}", traceId, e.getClass().getSimpleName());
            log.debug("Standalone verification failure detail", e);
            return new VerifyResult(source.sha256(), metadata.pageCount(), true,
                    VerificationState.VERIFIER_UNAVAILABLE, VerificationMode.EXTERNAL, details, checkedAt);
        }
    }

    private void validatePlacementBounds(PdfTempWorkspace.Captured source, SigningGateway.Placement placement) {
        pdf.read(source.path(), document -> {
            if (placement.pageIndex() >= document.getNumberOfPages()) {
                throw invalidPlacement("page_out_of_range");
            }
            var page = document.getPage(placement.pageIndex() + 1);
            var crop = page.getCropBox();
            var bounds = page.getMediaBox();
            var rect = placement.rect();
            if (page.getRotation() % 90 != 0
                    || rect.get(0) < Math.max(crop.getLeft(), bounds.getLeft())
                    || rect.get(1) < Math.max(crop.getBottom(), bounds.getBottom())
                    || rect.get(2) > Math.min(crop.getRight(), bounds.getRight())
                    || rect.get(3) > Math.min(crop.getTop(), bounds.getTop())) {
                throw invalidPlacement("rect_out_of_page_bounds");
            }
            return null;
        });
    }

    private SigningGateway.Placement normalizePlacement(PlacementInput placement) {
        if (placement == null) {
            return null;
        }
        var coordinates = placement.rect();
        if (placement.pageIndex() == null || placement.pageIndex() < 0
                || coordinates == null || coordinates.size() != 4
                || coordinates.stream().anyMatch(value -> value == null || !Double.isFinite(value))) {
            throw invalidPlacement("malformed_placement");
        }
        if (coordinates.get(0) >= coordinates.get(2) || coordinates.get(1) >= coordinates.get(3)) {
            throw invalidPlacement("inverted_rect");
        }
        return new SigningGateway.Placement(placement.pageIndex(),
                coordinates.stream().map(value -> value == 0.0 ? 0.0 : value).toList());
    }

    private ApiProblem invalidPlacement(String detail) {
        log.warn("pdf_sign result=REJECTED reason=INVALID_PLACEMENT detail={}", detail);
        return new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_SIGN_PLACEMENT",
                "The signature placement is invalid or unavailable.");
    }

    public record Capabilities(boolean enabled, boolean acceptsPlacement) {
    }

    public record PlacementInput(Integer pageIndex, List<Double> rect) {
    }

    public record SignResult(PdfTempWorkspace.Captured captured, int pageCount) {
    }

    public enum VerificationState {
        UNSIGNED, SIGNATURE_DETECTED, INTEGRITY_ONLY, VERIFIED, REJECTED, VERIFIER_UNAVAILABLE
    }

    public enum VerificationMode {
        NONE, LOCAL, EXTERNAL
    }

    public enum CertificateStatus {
        TRUSTED, UNTRUSTED, EXPIRED, INVALID
    }

    public record CertificateInfo(
            String subjectName,
            String subjectDn,
            String issuerName,
            String issuerDn,
            String serialNumber,
            int version,
            Instant notBefore,
            Instant notAfter,
            String publicKeyAlgorithm,
            Integer publicKeyBits,
            String signatureAlgorithm,
            String signatureAlgorithmOid,
            String sha256Fingerprint,
            List<String> keyUsage,
            List<String> extendedKeyUsage,
            boolean isCa,
            boolean selfSigned,
            Integer basicConstraints,
            List<String> extendedKeyUsageOids) {
        public CertificateInfo {
            keyUsage = keyUsage == null ? List.of() : List.copyOf(keyUsage);
            extendedKeyUsage = extendedKeyUsage == null ? List.of() : List.copyOf(extendedKeyUsage);
            extendedKeyUsageOids = extendedKeyUsageOids == null ? List.of() : List.copyOf(extendedKeyUsageOids);
        }
    }

    public record SignatureRawDetails(
            String filter,
            String subFilter,
            String signatureObjRef,
            String rawSignDate,
            String contactInfo,
            List<Long> byteRange,
            Integer contentsBytes,
            Integer contentsSlotBytes,
            Integer cmsVersion,
            Integer signerInfoVersion,
            String digestAlgorithmOid,
            String signatureMechanismName,
            String signatureMechanismOid,
            Integer docMdpPermission,
            String signingTimeSource,
            boolean timestampSignature,
            boolean hasTimestamp,
            Instant timestampAt,
            Boolean timestampImprintValid,
            String timestampAuthority,
            int ocspCount,
            int crlCount,
            CertificateInfo signingCertificate,
            List<CertificateInfo> certificateChain,
            String rawSigDictionary,
            String contentsHexPreview) {
        public SignatureRawDetails {
            byteRange = byteRange == null ? List.of() : List.copyOf(byteRange);
            certificateChain = certificateChain == null ? List.of() : List.copyOf(certificateChain);
        }
    }

    public record SignatureDetail(
            String fieldName,
            String signerName,
            String issuerName,
            Instant signedAt,
            boolean integrityValid,
            boolean coversWholeDocument,
            int revision,
            int totalRevisions,
            String digestAlgorithm,
            String encryptionAlgorithm,
            String reason,
            String location,
            CertificateStatus certificateStatus,
            Instant certNotBefore,
            Instant certNotAfter,
            String failureReason,
            PdfSignatureLocator.SignatureLocation sigLocation,
            SignatureRawDetails rawDetails) {
        public SignatureDetail(
                String fieldName,
                String signerName,
                String issuerName,
                Instant signedAt,
                boolean integrityValid,
                boolean coversWholeDocument,
                int revision,
                int totalRevisions,
                String digestAlgorithm,
                String encryptionAlgorithm,
                String reason,
                String location,
                CertificateStatus certificateStatus,
                Instant certNotBefore,
                Instant certNotAfter,
                String failureReason,
                PdfSignatureLocator.SignatureLocation sigLocation) {
            this(fieldName, signerName, issuerName, signedAt, integrityValid, coversWholeDocument, revision,
                    totalRevisions, digestAlgorithm, encryptionAlgorithm, reason, location, certificateStatus,
                    certNotBefore, certNotAfter, failureReason, sigLocation, null);
        }
    }

    public record VerifyResult(
            String sha256,
            int pageCount,
            boolean hasSignature,
            VerificationState state,
            VerificationMode mode,
            List<SignatureDetail> signatures,
            Instant checkedAt) {
    }
}
