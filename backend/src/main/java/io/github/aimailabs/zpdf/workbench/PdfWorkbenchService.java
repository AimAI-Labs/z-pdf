package io.github.aimailabs.zpdf.workbench;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.github.aimailabs.zpdf.error.ApiProblem;
import io.github.aimailabs.zpdf.pdf.PdfBrowserCache;
import io.github.aimailabs.zpdf.pdf.PdfCacheStore;
import io.github.aimailabs.zpdf.pdf.PdfContentStreamExtractor;
import io.github.aimailabs.zpdf.pdf.PdfCosExplorer;
import io.github.aimailabs.zpdf.pdf.PdfFields;
import io.github.aimailabs.zpdf.pdf.PdfFullRawStreamExtractor;
import io.github.aimailabs.zpdf.pdf.PdfInspection;
import io.github.aimailabs.zpdf.pdf.PdfLayerAnalyzer;
import io.github.aimailabs.zpdf.pdf.PdfPreflightService;
import io.github.aimailabs.zpdf.pdf.PdfResourceProfiler;
import io.github.aimailabs.zpdf.pdf.PdfSignatureLocator;
import io.github.aimailabs.zpdf.pdf.PdfXfaExtractor;
import io.github.aimailabs.zpdf.signing.SigningService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Read-only workbench inspection, diagnostics and cached file access. */
@Service
public class PdfWorkbenchService {
    private static final Logger log = LoggerFactory.getLogger(PdfWorkbenchService.class);

    private final PdfWorkbenchFiles files;
    private final PdfBrowserCache cacheStore;
    private final PdfInspection inspection;
    private final PdfSignatureLocator signatureLocator;
    private final PdfFields fields;
    private final PdfContentStreamExtractor streamExtractor;
    private final PdfFullRawStreamExtractor fullRawStreamExtractor;
    private final PdfLayerAnalyzer layerAnalyzer;
    private final PdfResourceProfiler resourceProfiler;
    private final PdfCosExplorer cosExplorer;
    private final PdfPreflightService preflightService;
    private final PdfXfaExtractor xfaExtractor;
    private final SigningService signing;
    private final WorkbenchProperties properties;

    public PdfWorkbenchService(PdfWorkbenchFiles files, PdfBrowserCache cacheStore, PdfInspection inspection,
            PdfSignatureLocator signatureLocator, PdfFields fields, PdfContentStreamExtractor streamExtractor,
            PdfFullRawStreamExtractor fullRawStreamExtractor, PdfLayerAnalyzer layerAnalyzer,
            PdfResourceProfiler resourceProfiler, PdfCosExplorer cosExplorer, PdfPreflightService preflightService,
            PdfXfaExtractor xfaExtractor, SigningService signing, WorkbenchProperties properties) {
        this.files = files;
        this.cacheStore = cacheStore;
        this.inspection = inspection;
        this.signatureLocator = signatureLocator;
        this.fields = fields;
        this.streamExtractor = streamExtractor;
        this.fullRawStreamExtractor = fullRawStreamExtractor;
        this.layerAnalyzer = layerAnalyzer;
        this.resourceProfiler = resourceProfiler;
        this.cosExplorer = cosExplorer;
        this.preflightService = preflightService;
        this.xfaExtractor = xfaExtractor;
        this.signing = signing;
        this.properties = properties;
    }

    private record DocumentDetails(PdfInspection.Metadata metadata, String readOnlyReason,
            List<PdfFields.Field> fields, List<PdfSignatureLocator.SignatureLocation> signatures) {
    }

    public InspectView inspect(PdfInput input, UUID traceId, boolean recordRecent) throws IOException {
        long started = System.nanoTime();
        try (var lease = files.acquireSource(input)) {
            var captured = lease.captured();
            var details = inspection.inspect(captured.path(), (document, meta) -> {
                String readOnly = readOnlyReason(meta);
                return new DocumentDetails(meta, readOnly,
                        meta.format() == PdfInspection.Format.ACROFORM
                                ? fields.read(document, readOnly == null) : List.of(),
                        meta.hasSignature() ? signatureLocator.analyze(document, captured.path()) : List.of());
            });
            var metadata = details.metadata();
            String reason = details.readOnlyReason();
            var fieldList = details.fields();
            if (reason == null && fieldList.stream().allMatch(PdfFields.Field::readOnly)) {
                reason = "NO_SUPPORTED_FIELDS";
            }
            List<String> warnings = fieldList.stream().anyMatch(field -> field.kind() == PdfFields.Kind.UNSUPPORTED)
                    ? List.of("UNSUPPORTED_FIELDS")
                    : List.of();
            boolean editable = reason == null;
            var capabilities = new Capabilities(editable, signing.canSign(metadata),
                    signing.canPlaceSignature(metadata), true);
            var signatures = details.signatures();
            List<String> locateMethods = signatures.stream()
                    .map(location -> location.locateMethod().name())
                    .distinct()
                    .toList();
            String resolvedFilename = (input.filename() == null || input.filename().isBlank()) && lease.fromCache()
                    ? cacheStore.readMetadata(captured.sha256())
                            .map(PdfCacheStore.CachedMetadata::name)
                            .orElseGet(() -> PdfCacheStore.fallbackName(captured.sha256()))
                    : input.filename();
            String name = PdfWorkbenchFiles.displayName(resolvedFilename);
            boolean cached = lease.fromCache() || cacheStore.put(captured, recordRecent);
            if (cached && recordRecent) {
                cacheStore.saveMetadata(new PdfCacheStore.CachedMetadata(
                        captured.sha256(),
                        name,
                        captured.size(),
                        metadata.pageCount(),
                        metadata.format().name(),
                        Instant.now(),
                        metadata.hasSignature(),
                        locateMethods));
            }
            log.info("pdf_op action=INSPECT result=SUCCEEDED traceId={} bytes={} pages={} format={} editable={} "
                    + "reason={} fields={} signatures={} locateMethods={} cacheHit={} cached={} durationMs={}",
                    traceId, captured.size(), metadata.pageCount(), metadata.format(), editable,
                    reason == null ? "-" : reason, fieldList.size(), signatures.size(), locateMethods,
                    lease.fromCache(), cached, elapsedMs(started));
            return new InspectView(name, captured.sha256(), captured.size(),
                    metadata.pageCount(), metadata.format(), metadata.hasSignature(), editable, reason,
                    fieldList, signatures, warnings, capabilities, cached, lease.fromCache(),
                    metadata.versionInfo(), metadata.pages());
        }
    }

    public List<PdfCacheStore.CachedMetadata> listRecent(Integer limit) {
        return cacheStore.listRecent(limit);
    }

    public void loadCached(String cacheKey, UUID traceId, PdfConsumer consumer) throws IOException {
        if (!PdfCacheStore.isValidKey(cacheKey)) {
            throw ApiProblem.badRequest("Invalid PDF cache key.");
        }
        long started = System.nanoTime();
        try (var cached = cacheStore.acquire(cacheKey).orElseThrow(() -> new ApiProblem(
                HttpStatus.GONE, "PDF_CACHE_MISS", "Cached PDF is no longer available. Please upload again."))) {
            var meta = cacheStore.readMetadata(cacheKey).orElse(null);
            String filename = PdfWorkbenchFiles.displayName(
                    meta != null ? meta.name() : PdfCacheStore.fallbackName(cacheKey));
            int pageCount = meta != null ? meta.pageCount() : 0;
            log.info("pdf_op action=CACHE_GET result=SUCCEEDED traceId={} bytes={} durationMs={}",
                    traceId, cached.captured().size(), elapsedMs(started));
            consumer.accept(new BinaryResult(filename, cached.captured().sha256(), cached.captured().size(),
                    pageCount, null, () -> Files.newInputStream(cached.captured().path()), Map.of(), true, true));
        }
    }

    public PdfCacheStore.DeleteOutcome deleteCached(String cacheKey, UUID traceId) throws IOException {
        if (!PdfCacheStore.isValidKey(cacheKey)) {
            throw ApiProblem.badRequest("Invalid PDF cache key.");
        }
        var outcome = cacheStore.delete(cacheKey);
        if (outcome == PdfCacheStore.DeleteOutcome.IN_USE) {
            throw new ApiProblem(HttpStatus.CONFLICT, "PDF_CACHE_BUSY",
                    "Cached PDF is currently in use. Try again shortly.");
        }
        log.info("pdf_op action=CACHE_DELETE result={} traceId={}", outcome, traceId);
        return outcome;
    }

    public PdfCacheStore.ClearResult clearCached(UUID traceId) throws IOException {
        var result = cacheStore.clearAll();
        log.info("pdf_op action=CACHE_CLEAR result=SUCCEEDED traceId={} deleted={} skipped={}",
                traceId, result.deleted(), result.skipped());
        return result;
    }

    public StreamView extractStream(PdfInput input, UUID traceId) throws IOException {
        long started = System.nanoTime();
        try (var lease = files.acquireSource(input)) {
            var captured = lease.captured();
            var extracted = streamExtractor.extract(captured.path());
            lease.cacheIfUploaded();
            log.info("pdf_op action=STREAM result=SUCCEEDED traceId={} bytes={} pages={} events={} truncated={} "
                    + "cacheHit={} durationMs={}",
                    traceId, captured.size(), extracted.pageCount(), extracted.totalEvents(),
                    extracted.eventsTruncated(), lease.fromCache(), elapsedMs(started));
            return new StreamView(captured.sha256(), extracted.pageCount(), extracted.totalEvents(),
                    extracted.eventsTruncated(), extracted.pages(), lease.fromCache());
        }
    }

    public RawStreamView extractRawStream(PdfInput input, UUID traceId) throws IOException {
        long started = System.nanoTime();
        try (var lease = files.acquireSource(input)) {
            var captured = lease.captured();
            var extracted = fullRawStreamExtractor.extract(captured.path());
            lease.cacheIfUploaded();
            log.info("pdf_op action=RAW_STREAM result=SUCCEEDED traceId={} bytes={} pages={} objects={} streams={} "
                    + "chars={} truncated={} cacheHit={} durationMs={}",
                    traceId, captured.size(), extracted.pageCount(), extracted.totalObjects(),
                    extracted.totalStreams(), extracted.totalChars(), extracted.truncated(),
                    lease.fromCache(), elapsedMs(started));
            return new RawStreamView(
                    captured.sha256(),
                    extracted.pageCount(),
                    extracted.totalObjects(),
                    extracted.totalStreams(),
                    extracted.totalChars(),
                    extracted.truncated(),
                    extracted.documentHeader(),
                    extracted.pages(),
                    lease.fromCache());
        }
    }

    public LayersView analyzeLayers(PdfInput input, UUID traceId) throws IOException {
        long started = System.nanoTime();
        try (var lease = files.acquireSource(input)) {
            var captured = lease.captured();
            var analysis = layerAnalyzer.analyze(captured.path());
            lease.cacheIfUploaded();
            log.info("pdf_op action=LAYERS result=SUCCEEDED traceId={} bytes={} pages={} revisions={} ocg={} "
                    + "cacheHit={} durationMs={}",
                    traceId, captured.size(), analysis.pageCount(), analysis.revisionCount(),
                    analysis.ocgLayers().size(), lease.fromCache(), elapsedMs(started));
            return new LayersView(
                    captured.sha256(),
                    analysis.pageCount(),
                    analysis.totalBytes(),
                    analysis.revisionCount(),
                    analysis.historyTruncated(),
                    analysis.revisions(),
                    analysis.ocgLayers(),
                    lease.fromCache());
        }
    }

    public ResourcesView profileResources(PdfInput input, UUID traceId) throws IOException {
        long started = System.nanoTime();
        try (var lease = files.acquireSource(input)) {
            var captured = lease.captured();
            var profile = resourceProfiler.profile(captured.path(), captured.size());
            lease.cacheIfUploaded();
            log.info("pdf_op action=RESOURCES result=SUCCEEDED traceId={} bytes={} pages={} objects={} fonts={} "
                    + "images={} cacheHit={} durationMs={}",
                    traceId, captured.size(), profile.pageCount(), profile.totalObjects(),
                    profile.fonts().size(), profile.images().size(), lease.fromCache(), elapsedMs(started));
            return new ResourcesView(
                    captured.sha256(),
                    profile.fileBytes(),
                    profile.pageCount(),
                    profile.totalObjects(),
                    profile.totalStreamBytes(),
                    profile.buckets(),
                    profile.topObjects(),
                    profile.fonts(),
                    profile.images(),
                    lease.fromCache());
        }
    }

    public CosRootView cosRoot(PdfInput input, UUID traceId) throws IOException {
        long started = System.nanoTime();
        try (var lease = files.acquireSource(input)) {
            var captured = lease.captured();
            var root = cosExplorer.readRoot(captured.path());
            lease.cacheIfUploaded();
            log.info("pdf_op action=COS_ROOT result=SUCCEEDED traceId={} objects={} listed={} truncated={} pages={} "
                    + "cacheHit={} durationMs={}",
                    traceId, root.objectCount(), root.objects().size(), root.objectsTruncated(),
                    root.pages().size(), lease.fromCache(), elapsedMs(started));
            return new CosRootView(
                    captured.sha256(),
                    root.xrefType(),
                    root.objectCount(),
                    root.catalogObjNum(),
                    root.catalogGenNum(),
                    root.infoObjNum(),
                    root.infoGenNum(),
                    root.trailerEntries(),
                    root.pages(),
                    root.objects(),
                    root.objectsTruncated(),
                    lease.fromCache());
        }
    }

    public CosNodeView cosNode(PdfInput input, int objNum, int genNum, boolean includeStream, UUID traceId)
            throws IOException {
        long started = System.nanoTime();
        try (var lease = files.acquireSource(input)) {
            var captured = lease.captured();
            var node = cosExplorer.readNode(captured.path(), objNum, genNum, includeStream);
            lease.cacheIfUploaded();
            log.info("pdf_op action=COS_NODE result=SUCCEEDED traceId={} objNum={} type={} includeStream={} "
                    + "cacheHit={} durationMs={}",
                    traceId, objNum, node.type(), includeStream, lease.fromCache(), elapsedMs(started));
            return new CosNodeView(
                    captured.sha256(),
                    node.objNum(),
                    node.genNum(),
                    node.objRef(),
                    node.type(),
                    node.summary(),
                    node.entries(),
                    node.stream(),
                    lease.fromCache());
        }
    }

    public PreflightView preflight(PdfInput input, UUID traceId) throws IOException {
        long started = System.nanoTime();
        try (var lease = files.acquireSource(input)) {
            var captured = lease.captured();
            var report = preflightService.check(captured.path(), captured.size());
            lease.cacheIfUploaded();
            log.info("pdf_op action=PREFLIGHT result=SUCCEEDED traceId={} score={} pass={} warn={} fail={} "
                    + "cacheHit={} durationMs={}",
                    traceId, report.score(), report.passCount(), report.warnCount(), report.failCount(),
                    lease.fromCache(), elapsedMs(started));
            return new PreflightView(
                    captured.sha256(),
                    report.score(),
                    report.passCount(),
                    report.warnCount(),
                    report.failCount(),
                    report.items(),
                    lease.fromCache());
        }
    }

    public XfaView extractXfa(PdfInput input, UUID traceId) throws IOException {
        long started = System.nanoTime();
        try (var lease = files.acquireSource(input)) {
            var captured = lease.captured();
            var extracted = xfaExtractor.extract(captured.path());
            lease.cacheIfUploaded();
            log.info("pdf_op action=XFA result=SUCCEEDED traceId={} bytes={} present={} packets={} entries={} "
                    + "templateFields={} truncated={} cacheHit={} durationMs={}",
                    traceId, captured.size(), extracted.present(), extracted.packets().size(),
                    extracted.entries().size(), extracted.templateFields().size(),
                    extracted.dataXmlTruncated() || extracted.entriesTruncated() || extracted.templateFieldsTruncated(),
                    lease.fromCache(), elapsedMs(started));
            return new XfaView(captured.sha256(), extracted.present(), extracted.dataRoot(), extracted.dataXml(),
                    extracted.dataXmlTruncated(), extracted.entries(), extracted.entriesTruncated(),
                    extracted.packets(), extracted.templateEditable(), extracted.templateFields(),
                    extracted.templateFieldsTruncated(), lease.fromCache());
        }
    }

    private String readOnlyReason(PdfInspection.Metadata metadata) {
        if (metadata.hasSignature()) {
            return "SIGNATURE_PRESENT";
        }
        if (metadata.format() == PdfInspection.Format.XFA || metadata.format() == PdfInspection.Format.HYBRID_XFA) {
            return "XFA_VIEW_ONLY";
        }
        if (!properties.features().writeEnabled()) {
            return "WRITE_DISABLED";
        }
        if (metadata.format() == PdfInspection.Format.PLAIN) {
            return "PREVIEW_ONLY";
        }
        return null;
    }

    private static long elapsedMs(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000L;
    }

    public record PdfInput(String filename, InputStream stream, String cacheKey) {
        public static PdfInput uploaded(String filename, InputStream stream) {
            return new PdfInput(filename, Objects.requireNonNull(stream, "PDF input stream is required"), null);
        }

        public static PdfInput cached(String filename, String cacheKey) {
            return new PdfInput(filename, null, cacheKey);
        }
    }

    @FunctionalInterface
    public interface PdfConsumer {
        void accept(BinaryResult result) throws IOException;
    }

    @FunctionalInterface
    public interface StreamSupplier {
        InputStream open() throws IOException;
    }

    public record BinaryResult(String filename, String sha256, long byteLength, int pageCount,
            SigningService.VerificationState signatureState, StreamSupplier content,
            Map<String, String> extraHeaders, boolean cached, boolean cacheHit) {
    }

    public record Capabilities(boolean canEdit, boolean canSign, boolean canPlaceSignature, boolean canVerify) {
    }

    public record InspectView(String name, String sha256, long byteLength, int pageCount, PdfInspection.Format format,
            boolean hasSignature, boolean editable, String reason, List<PdfFields.Field> fields,
            List<PdfSignatureLocator.SignatureLocation> signatures, List<String> warnings,
            Capabilities capabilities, boolean cached, boolean cacheHit,
            PdfInspection.VersionInfo versionInfo, List<PdfInspection.PageGeometry> pages) {
    }

    public record StreamView(String sha256, int pageCount, int totalEvents, boolean eventsTruncated,
            List<PdfContentStreamExtractor.PageStream> pages, boolean cacheHit) {
    }

    public record RawStreamView(String sha256, int pageCount, int totalObjects, int totalStreams, int totalChars,
            boolean truncated, String documentHeader, List<PdfFullRawStreamExtractor.PageRawSection> pages,
            boolean cacheHit) {
    }

    public record LayersView(String sha256, int pageCount, long totalBytes, int revisionCount,
            boolean historyTruncated, List<PdfLayerAnalyzer.RevisionLayer> revisions, List<PdfLayerAnalyzer.OcgLayer> ocgLayers,
            boolean cacheHit) {
    }

    public record ResourcesView(
            String sha256,
            long fileBytes,
            int pageCount,
            int totalObjects,
            long totalStreamBytes,
            List<PdfResourceProfiler.SizeBucket> buckets,
            List<PdfResourceProfiler.LargeObject> topObjects,
            List<PdfResourceProfiler.FontEntry> fonts,
            List<PdfResourceProfiler.ImageEntry> images,
            boolean cacheHit) {
    }

    public record CosRootView(
            String sha256,
            String xrefType,
            int objectCount,
            Integer catalogObjNum,
            Integer catalogGenNum,
            Integer infoObjNum,
            Integer infoGenNum,
            List<PdfCosExplorer.CosEntry> trailerEntries,
            List<PdfCosExplorer.PageRef> pages,
            List<PdfCosExplorer.CosObjectSummary> objects,
            boolean objectsTruncated,
            boolean cacheHit) {
    }

    public record CosNodeView(
            String sha256,
            int objNum,
            int genNum,
            String objRef,
            String type,
            String summary,
            List<PdfCosExplorer.CosEntry> entries,
            PdfCosExplorer.StreamPreview stream,
            boolean cacheHit) {
    }

    public record PreflightView(
            String sha256,
            int score,
            int passCount,
            int warnCount,
            int failCount,
            List<PdfPreflightService.CheckItem> items,
            boolean cacheHit) {
    }

    public record XfaView(String sha256, boolean present, String dataRoot, String dataXml, boolean dataXmlTruncated,
            List<PdfXfaExtractor.XfaEntry> entries, boolean entriesTruncated, List<PdfXfaExtractor.XfaPacket> packets,
            boolean templateEditable, List<PdfXfaExtractor.XfaTemplateField> templateFields,
            boolean templateFieldsTruncated, boolean cacheHit) {
    }
}
