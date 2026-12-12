package io.github.aimailabs.zpdf.workbench;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;

import io.github.aimailabs.zpdf.pdf.PdfInspection;
import io.github.aimailabs.zpdf.signing.MockStampService;
import io.github.aimailabs.zpdf.signing.SigningService;
import io.github.aimailabs.zpdf.workbench.PdfWorkbenchFiles.CheckedOutput;
import io.github.aimailabs.zpdf.workbench.PdfWorkbenchService.PdfConsumer;
import io.github.aimailabs.zpdf.workbench.PdfWorkbenchService.PdfInput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
class PdfSigningOperations {
    private static final Logger log = LoggerFactory.getLogger(PdfSigningOperations.class);
    private final PdfWorkbenchFiles files;
    private final PdfInspection inspection;
    private final SigningService signing;
    private final MockStampService mockStamp;

    PdfSigningOperations(PdfWorkbenchFiles files, PdfInspection inspection, SigningService signing,
            MockStampService mockStamp) {
        this.files = files;
        this.inspection = inspection;
        this.signing = signing;
        this.mockStamp = mockStamp;
    }

    public void sign(PdfInput input, SigningService.PlacementInput placement,
            UUID traceId, PdfConsumer consumer) throws IOException {
        files.write(input, "SIGN", "signed", traceId, consumer, (source, metadata, targetTemp) -> {
            // SigningService returns only after structural inspection and the configured verifier's PASSED verdict.
            var signed = signing.sign(source, metadata, targetTemp, placement, traceId);
            return new CheckedOutput(signed.captured(), signed.pageCount(), SigningService.VerificationState.VERIFIED,
                    Map.of());
        });
    }

    public void mockStamp(PdfInput input, MockStampService.StampOptions options,
            byte[] sealImage, UUID traceId, PdfConsumer consumer) throws IOException {
        files.write(input, "MOCK_STAMP", "stamped", traceId, consumer, (source, metadata, targetTemp) -> {
            var stamped = mockStamp.stamp(source, metadata, targetTemp, options, sealImage, traceId);
            Map<String, String> headers = Map.of(
                    "X-Pdf-Signature-Added", Boolean.toString(stamped.signatureAdded()),
                    "X-Pdf-Stamp-Mode", stamped.resolvedMode(),
                    "X-Pdf-Stamp-Page", Integer.toString(stamped.targetPageNumber()),
                    "X-Pdf-Stamp-All-Pages", Boolean.toString(stamped.allPages()));
            return new CheckedOutput(stamped.captured(), stamped.pageCount(), stamped.signatureState(), headers);
        });
    }

    public SigningService.VerifyResult verify(PdfInput input, UUID traceId) throws IOException {
        long started = System.nanoTime();
        try (var lease = files.acquireSource(input)) {
            var captured = lease.captured();
            var metadata = inspection.inspect(captured.path());
            lease.cacheIfUploaded();
            var result = signing.verify(captured, metadata, traceId);
            log.info("pdf_op action=VERIFY result={} traceId={} bytes={} pages={} cacheHit={} durationMs={}",
                    result.state(), traceId, captured.size(), metadata.pageCount(), lease.fromCache(),
                    (System.nanoTime() - started) / 1_000_000L);
            return result;
        }
    }
}
