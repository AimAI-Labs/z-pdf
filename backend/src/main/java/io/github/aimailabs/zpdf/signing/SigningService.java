package io.github.aimailabs.zpdf.signing;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.github.aimailabs.zpdf.api.ApiProblem;
import io.github.aimailabs.zpdf.pdf.PdfInspection;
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

    public SigningService(SigningConfiguration configuration, PdfInspection pdf) {
        this.configuration = configuration;
        this.pdf = pdf;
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
            throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "SIGNING_DISABLED", "Signing is unavailable.");
        }
        var verifier = configuration.verifier(gateway.key());
        if (verifier == null) {
            throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "SIGNING_DISABLED", "Signing verifier is unavailable.");
        }
        if (metadata.hasSignature() || metadata.format() == PdfInspection.Format.XFA
                || metadata.format() == PdfInspection.Format.HYBRID_XFA) {
            throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_READ_ONLY", "This PDF cannot be signed.");
        }

        SigningGateway.Placement placement = normalizePlacement(placementInput);
        if (placement != null) {
            if (!gateway.acceptsPlacement()) {
                throw invalidPlacement();
            }
            validatePlacementBounds(source, placement);
        }

        UUID requestId = UUID.randomUUID();
        var input = new SigningGateway.Input(requestId, source.sha256(), placement);
        SigningGateway.Outcome outcome;
        try {
            outcome = gateway.sign(input, source.path());
        } catch (IOException | RuntimeException e) {
            log.warn("Signing dispatch failed traceId={} provider={} type={}", traceId, gateway.key(),
                    e.getClass().getSimpleName());
            throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "SIGN_PROVIDER_UNAVAILABLE",
                    "The signing platform is temporarily unavailable.");
        }

        switch (outcome) {
            case SigningGateway.NotExecuted ignored -> throw new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT,
                    "SIGN_NOT_EXECUTED", "The signing platform confirmed that signing was not executed.");
            case SigningGateway.Unavailable ignored -> throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE,
                    "SIGN_PROVIDER_UNAVAILABLE", "The signing platform is temporarily unavailable.");
            case SigningGateway.Unknown ignored -> throw new ApiProblem(HttpStatus.BAD_GATEWAY,
                    "SIGN_OUTCOME_UNKNOWN", "The signing outcome could not be confirmed.");
            case SigningGateway.Signed signed -> {
                if (signed.content() == null) {
                    throw new ApiProblem(HttpStatus.BAD_GATEWAY, "SIGN_RESULT_INVALID",
                            "The signed PDF content is missing.");
                }
                PdfTempWorkspace.Captured result;
                try (InputStream stream = signed.content().open()) {
                    if (stream == null) {
                        throw new ApiProblem(HttpStatus.BAD_GATEWAY, "SIGN_RESULT_INVALID",
                                "The signed PDF stream is unavailable.");
                    }
                    result = output.capture(stream);
                } catch (PdfTempWorkspace.LimitExceeded e) {
                    throw new ApiProblem(HttpStatus.BAD_GATEWAY, "SIGN_RESULT_TOO_LARGE",
                            "The signed PDF exceeds the allowed size limit.");
                } catch (ApiProblem e) {
                    throw new ApiProblem(HttpStatus.BAD_GATEWAY, "SIGN_RESULT_INVALID",
                            "The signed PDF could not be read.");
                }

                PdfInspection.Metadata signedMetadata;
                try {
                    signedMetadata = pdf.inspect(result.path());
                } catch (ApiProblem e) {
                    throw new ApiProblem(HttpStatus.BAD_GATEWAY, "SIGN_RESULT_INVALID",
                            "The signed PDF failed structural inspection.");
                }
                if (!signedMetadata.hasSignature() || signedMetadata.pageCount() != metadata.pageCount()) {
                    throw new ApiProblem(HttpStatus.BAD_GATEWAY, "SIGN_RESULT_INVALID",
                            "The signed PDF does not contain a valid signature or changed page count.");
                }

                SigningVerifier.Verdict verdict;
                try {
                    verdict = verifier.verifySigned(input, signed.providerReference(), source.path(), result.path());
                } catch (IOException | RuntimeException e) {
                    log.warn("Signing verification error traceId={} provider={} type={}", traceId, gateway.key(),
                            e.getClass().getSimpleName());
                    throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "SIGN_VERIFIER_UNAVAILABLE",
                            "The designated signature verifier is temporarily unavailable.");
                }
                if (verdict == SigningVerifier.Verdict.UNAVAILABLE) {
                    throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "SIGN_VERIFIER_UNAVAILABLE",
                            "The designated signature verifier is temporarily unavailable.");
                }
                if (verdict != SigningVerifier.Verdict.PASSED) {
                    throw new ApiProblem(HttpStatus.BAD_GATEWAY, "SIGN_VERIFICATION_FAILED",
                            "The signed PDF did not pass signature verification.");
                }

                return new SignResult(result, signedMetadata.pageCount());
            }
        }
    }

    public VerifyResult verify(PdfTempWorkspace.Captured source, PdfInspection.Metadata metadata, UUID traceId) {
        Instant checkedAt = Instant.now();
        if (!metadata.hasSignature()) {
            return new VerifyResult(source.sha256(), metadata.pageCount(), false, VerificationState.UNSIGNED, checkedAt);
        }

        var verifier = configuration.activeVerifier();
        if (verifier == null) {
            return new VerifyResult(source.sha256(), metadata.pageCount(), true, VerificationState.SIGNATURE_DETECTED,
                    checkedAt);
        }

        try {
            var verdict = verifier.verifyStandalone(source.path());
            VerificationState state = switch (verdict) {
                case PASSED -> VerificationState.VERIFIED;
                case REJECTED -> VerificationState.REJECTED;
                case UNAVAILABLE -> VerificationState.VERIFIER_UNAVAILABLE;
            };
            return new VerifyResult(source.sha256(), metadata.pageCount(), true, state, checkedAt);
        } catch (IOException | RuntimeException e) {
            log.warn("Standalone verification error traceId={} type={}", traceId, e.getClass().getSimpleName());
            return new VerifyResult(source.sha256(), metadata.pageCount(), true,
                    VerificationState.VERIFIER_UNAVAILABLE, checkedAt);
        }
    }

    private void validatePlacementBounds(PdfTempWorkspace.Captured source, SigningGateway.Placement placement) {
        pdf.read(source.path(), document -> {
            if (placement.pageIndex() >= document.getNumberOfPages()) {
                throw invalidPlacement();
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
                throw invalidPlacement();
            }
            return null;
        });
    }

    private static SigningGateway.Placement normalizePlacement(PlacementInput placement) {
        if (placement == null) {
            return null;
        }
        var coordinates = placement.rect();
        if (placement.pageIndex() == null || placement.pageIndex() < 0
                || coordinates == null || coordinates.size() != 4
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

    public record PlacementInput(Integer pageIndex, List<Double> rect) {
    }

    public record SignResult(PdfTempWorkspace.Captured captured, int pageCount) {
    }

    public enum VerificationState {
        UNSIGNED, SIGNATURE_DETECTED, VERIFIED, REJECTED, VERIFIER_UNAVAILABLE
    }

    public record VerifyResult(String sha256, int pageCount, boolean hasSignature, VerificationState state,
            Instant checkedAt) {
    }
}
