package io.github.aimailabs.zpdf.workbench;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.github.aimailabs.zpdf.error.ApiProblem;
import io.github.aimailabs.zpdf.pdf.PdfBrowserCache;
import io.github.aimailabs.zpdf.pdf.PdfCacheStore;
import io.github.aimailabs.zpdf.pdf.PdfInspection;
import io.github.aimailabs.zpdf.pdf.PdfTempWorkspace;
import io.github.aimailabs.zpdf.signing.SigningService;
import io.github.aimailabs.zpdf.workbench.PdfWorkbenchService.BinaryResult;
import io.github.aimailabs.zpdf.workbench.PdfWorkbenchService.PdfConsumer;
import io.github.aimailabs.zpdf.workbench.PdfWorkbenchService.PdfInput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Holds all input leases and the output file through synchronous response transfer. */
@Component
class PdfWorkbenchFiles {
    private static final Logger log = LoggerFactory.getLogger(PdfWorkbenchFiles.class);
    private final PdfTempWorkspace workspace;
    private final PdfBrowserCache cacheStore;
    private final PdfInspection inspection;
    private final WorkbenchProperties properties;

    PdfWorkbenchFiles(PdfTempWorkspace workspace, PdfBrowserCache cacheStore,
            PdfInspection inspection, WorkbenchProperties properties) {
        this.workspace = workspace;
        this.cacheStore = cacheStore;
        this.inspection = inspection;
        this.properties = properties;
    }

    record CheckedOutput(PdfTempWorkspace.Captured file, int pageCount,
            SigningService.VerificationState signatureState, Map<String, String> headers) {
        CheckedOutput(PdfTempWorkspace.Captured file, int pageCount) {
            this(file, pageCount, null, Map.of());
        }
    }

    @FunctionalInterface
    interface Operation {
        CheckedOutput writeAndCheck(PdfTempWorkspace.Captured source, PdfInspection.Metadata metadata,
                PdfTempWorkspace.TempFile target) throws IOException;
    }

    @FunctionalInterface
    interface Merge {
        CheckedOutput writeAndCheck(List<Path> paths, PdfTempWorkspace.TempFile target) throws IOException;
    }

    void write(PdfInput input, String action, String suffix, UUID traceId, PdfConsumer consumer,
            Operation operation) throws IOException {
        requireWrites();
        long started = System.nanoTime();
        try (var lease = acquireSource(input); var target = workspace.allocate()) {
            var source = lease.captured();
            var metadata = inspection.inspect(source.path());
            var checked = operation.writeAndCheck(source, metadata, target);
            lease.cacheIfUploaded();
            publish(checked, suffixedName(input.filename(), suffix), action, traceId, started, lease.fromCache(), consumer);
        }
    }

    void merge(List<PdfInput> inputs, UUID traceId, PdfConsumer consumer, Merge operation) throws IOException {
        requireWrites();
        if (inputs == null || inputs.size() < 2 || inputs.size() > 10) {
            throw ApiProblem.badRequest("Provide between 2 and 10 PDF files to merge.");
        }
        long started = System.nanoTime();
        long maxTotalBytes = properties.limits().maxUploadBytes();
        long totalBytes = 0L;
        List<SourceLease> leases = new ArrayList<>(inputs.size());
        try (var targetTemp = workspace.allocate()) {
            List<Path> paths = new ArrayList<>(inputs.size());
            for (PdfInput item : inputs) {
                SourceLease lease = acquireSource(item);
                leases.add(lease);
                totalBytes += lease.captured().size();
                if (totalBytes > maxTotalBytes) {
                    throw new ApiProblem(HttpStatus.CONTENT_TOO_LARGE, "PDF_TOO_LARGE",
                            "Combined PDF upload size exceeds limit.");
                }
                paths.add(lease.captured().path());
            }
            var checked = operation.writeAndCheck(paths, targetTemp);
            publish(checked, "merged-sample.pdf", "MERGE", traceId, started, false, consumer);
        } finally {
            for (SourceLease lease : leases) {
                try {
                    lease.close();
                } catch (IOException ignored) {
                    log.warn("pdf_lease action=CLOSE result=FAILED traceId={}", traceId);
                }
            }
        }
    }

    private void publish(CheckedOutput checked, String filename, String action, UUID traceId, long started,
            boolean cacheHit, PdfConsumer consumer) throws IOException {
        var result = checked.file();
        boolean cached = cacheStore.put(result);
        consumer.accept(new BinaryResult(filename, result.sha256(), result.size(), checked.pageCount(),
                checked.signatureState(), () -> Files.newInputStream(result.path()), checked.headers(), cached, cacheHit));
        log.info("pdf_op action={} result=SUCCEEDED traceId={} bytes={} pages={} cacheHit={} cached={} durationMs={}",
                action, traceId, result.size(), checked.pageCount(), cacheHit, cached,
                (System.nanoTime() - started) / 1_000_000L);
    }

    SourceLease acquireSource(PdfInput input) throws IOException {
        Objects.requireNonNull(input, "PdfInput is required");
        if (input.stream() != null) {
            var temp = workspace.allocate();
            try {
                var captured = temp.capture(input.stream());
                return new SourceLease(temp, null, captured);
            } catch (IOException | RuntimeException e) {
                try {
                    temp.close();
                } catch (IOException suppressed) {
                    e.addSuppressed(suppressed);
                }
                throw e;
            }
        }
        String cacheKey = input.cacheKey();
        if (!PdfCacheStore.isValidKey(cacheKey)) {
            throw ApiProblem.badRequest("Invalid PDF cache key.");
        }
        var cached = cacheStore.acquire(cacheKey).orElseThrow(() -> new ApiProblem(
                HttpStatus.GONE, "PDF_CACHE_MISS", "Cached PDF is no longer available. Please upload again."));
        return new SourceLease(null, cached, cached.captured());
    }

    private void requireWrites() {
        if (!properties.features().writeEnabled()) {
            throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "WRITE_DISABLED", "PDF writes are disabled.");
        }
    }

    static String displayName(String name) {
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

    private static String suffixedName(String original, String suffix) {
        String base = displayName(original);
        if (base.toLowerCase().endsWith(".pdf") && base.length() > 4) {
            return base.substring(0, base.length() - 4) + "-" + suffix + ".pdf";
        }
        return base + "-" + suffix + ".pdf";
    }

    final class SourceLease implements AutoCloseable {
        private final PdfTempWorkspace.TempFile tempFile;
        private final PdfCacheStore.CachedFile cachedFile;
        private final PdfTempWorkspace.Captured captured;

        private SourceLease(PdfTempWorkspace.TempFile tempFile, PdfCacheStore.CachedFile cachedFile,
                PdfTempWorkspace.Captured captured) {
            this.tempFile = tempFile;
            this.cachedFile = cachedFile;
            this.captured = captured;
        }

        PdfTempWorkspace.Captured captured() {
            return captured;
        }

        boolean fromCache() {
            return cachedFile != null;
        }

        boolean cacheIfUploaded() {
            return fromCache() || cacheStore.put(captured);
        }

        @Override
        public void close() throws IOException {
            if (cachedFile != null) {
                cachedFile.close();
            }
            if (tempFile != null) {
                tempFile.close();
            }
        }
    }
}
