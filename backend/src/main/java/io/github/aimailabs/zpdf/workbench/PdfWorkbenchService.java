package io.github.aimailabs.zpdf.workbench;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.time.Instant;
import java.util.LinkedHashMap;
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
import io.github.aimailabs.zpdf.pdf.PdfDocumentTransformService;
import io.github.aimailabs.zpdf.pdf.PdfFields;
import io.github.aimailabs.zpdf.pdf.PdfFullRawStreamExtractor;
import io.github.aimailabs.zpdf.pdf.PdfInspection;
import io.github.aimailabs.zpdf.pdf.PdfLayerAnalyzer;
import io.github.aimailabs.zpdf.pdf.PdfPageSurgeryService;
import io.github.aimailabs.zpdf.pdf.PdfPreflightService;
import io.github.aimailabs.zpdf.pdf.PdfResourceProfiler;
import io.github.aimailabs.zpdf.pdf.PdfSignatureLocator;
import io.github.aimailabs.zpdf.pdf.PdfTempWorkspace;
import io.github.aimailabs.zpdf.pdf.PdfTextEditor;
import io.github.aimailabs.zpdf.pdf.PdfXfaExtractor;
import io.github.aimailabs.zpdf.pdf.PdfXfaTemplateEditor;
import io.github.aimailabs.zpdf.signing.MockStampService;
import io.github.aimailabs.zpdf.signing.SigningService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * PDF 工作台核心编排服务：负责临时解析、编辑写回、同步签章与验签，并在校验通过后按配置缓存 PDF。
 */
@Service
public class PdfWorkbenchService {
    private static final Logger log = LoggerFactory.getLogger(PdfWorkbenchService.class);

    private final PdfTempWorkspace workspace;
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
    private final PdfDocumentTransformService transformService;
    private final PdfPageSurgeryService pageSurgeryService;
    private final PdfXfaExtractor xfaExtractor;
    private final PdfXfaTemplateEditor xfaTemplateEditor;
    private final PdfTextEditor textEditor;
    private final SigningService signing;
    private final MockStampService mockStamp;
    private final WorkbenchProperties properties;

    public PdfWorkbenchService(PdfTempWorkspace workspace, PdfBrowserCache cacheStore, PdfInspection inspection,
            PdfSignatureLocator signatureLocator, PdfFields fields, PdfContentStreamExtractor streamExtractor,
            PdfFullRawStreamExtractor fullRawStreamExtractor, PdfLayerAnalyzer layerAnalyzer,
            PdfResourceProfiler resourceProfiler, PdfCosExplorer cosExplorer, PdfPreflightService preflightService,
            PdfDocumentTransformService transformService, PdfPageSurgeryService pageSurgeryService,
            PdfXfaExtractor xfaExtractor, PdfXfaTemplateEditor xfaTemplateEditor, PdfTextEditor textEditor,
            SigningService signing, MockStampService mockStamp, WorkbenchProperties properties) {
        this.workspace = workspace;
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
        this.transformService = transformService;
        this.pageSurgeryService = pageSurgeryService;
        this.xfaExtractor = xfaExtractor;
        this.xfaTemplateEditor = xfaTemplateEditor;
        this.textEditor = textEditor;
        this.signing = signing;
        this.mockStamp = mockStamp;
        this.properties = properties;
    }

    public InspectView inspect(PdfInput input, UUID traceId, boolean recordRecent) throws IOException {
        long started = System.nanoTime();
        try (var lease = acquireSource(input)) {
            var captured = lease.captured();
            var metadata = inspection.inspect(captured.path());
            String reason = readOnlyReason(metadata);
            List<PdfFields.Field> fieldList = metadata.format() == PdfInspection.Format.ACROFORM
                    ? fields.read(captured.path(), reason == null)
                    : List.of();
            if (reason == null && fieldList.stream().allMatch(PdfFields.Field::readOnly)) {
                reason = "NO_SUPPORTED_FIELDS";
            }
            List<String> warnings = fieldList.stream().anyMatch(field -> field.kind() == PdfFields.Kind.UNSUPPORTED)
                    ? List.of("UNSUPPORTED_FIELDS")
                    : List.of();
            boolean editable = reason == null;
            var capabilities = new Capabilities(editable, signing.canSign(metadata),
                    signing.canPlaceSignature(metadata), true);
            List<PdfSignatureLocator.SignatureLocation> signatures = metadata.hasSignature()
                    ? signatureLocator.inspect(captured.path())
                    : List.of();
            List<String> locateMethods = signatures.stream()
                    .map(location -> location.locateMethod().name())
                    .distinct()
                    .toList();
            String name = displayName(input.filename());
            boolean cached = lease.cacheIfUploaded(cacheStore);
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

    public List<PdfCacheStore.CachedMetadata> listRecent(int limit) {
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
            String filename = displayName(meta != null ? meta.name() : null);
            int pageCount = meta != null ? meta.pageCount() : 0;
            log.info("pdf_op action=CACHE_GET result=SUCCEEDED traceId={} bytes={} durationMs={}",
                    traceId, cached.captured().size(), elapsedMs(started));
            consumer.accept(new BinaryResult(filename, cached.captured().sha256(), cached.captured().size(),
                    pageCount, null, () -> Files.newInputStream(cached.captured().path()), Map.of(), true, true));
        }
    }

    public void edit(PdfInput input, List<PdfFields.Change> changes, UUID traceId,
            PdfConsumer consumer) throws IOException {
        requireWrites();
        long started = System.nanoTime();
        try (var lease = acquireSource(input); var targetTemp = workspace.allocate()) {
            var source = lease.captured();
            var metadata = inspection.inspect(source.path());
            if (metadata.hasSignature() || metadata.format() != PdfInspection.Format.ACROFORM) {
                throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_READ_ONLY", "This PDF cannot be edited.");
            }
            lease.cacheIfUploaded(cacheStore);
            Map<String, Object> expected;
            try (OutputStream out = targetTemp.open()) {
                expected = fields.save(source.path(), out, changes);
            }
            var result = targetTemp.captured();
            var resultMeta = inspection.inspect(result.path());
            if (resultMeta.hasSignature() || resultMeta.format() != metadata.format()
                    || resultMeta.pageCount() != metadata.pageCount()) {
                throw PdfInspection.invalid();
            }
            fields.confirm(result.path(), expected);
            boolean resultCached = cacheStore.put(result);

            log.info("pdf_op action=EDIT result=SUCCEEDED traceId={} bytes={} pages={} changes={} cacheHit={} "
                    + "cached={} durationMs={}",
                    traceId, result.size(), resultMeta.pageCount(), changes == null ? 0 : changes.size(),
                    lease.fromCache(), resultCached, elapsedMs(started));
            consumer.accept(new BinaryResult(suffixedName(input.filename(), "edited"), result.sha256(),
                    result.size(), resultMeta.pageCount(), null, () -> Files.newInputStream(result.path()),
                    Map.of(), resultCached, lease.fromCache()));
        }
    }

    /**
     * 页面文本编辑：改写内容流让原文字失效（必要时矩形覆盖），再在目标基线重绘新文本并生成新 PDF。
     */
    public void textEdit(PdfInput input, List<PdfTextEditor.Change> changes, UUID traceId,
            PdfConsumer consumer) throws IOException {
        requireWrites();
        long started = System.nanoTime();
        try (var lease = acquireSource(input); var targetTemp = workspace.allocate()) {
            var source = lease.captured();
            var metadata = inspection.inspect(source.path());
            if (metadata.hasSignature()) {
                throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_READ_ONLY",
                        "A signed PDF cannot be text-edited.");
            }
            lease.cacheIfUploaded(cacheStore);
            PdfTextEditor.Outcome outcome;
            try (OutputStream out = targetTemp.open()) {
                outcome = textEditor.apply(source.path(), out, changes);
            }
            var result = targetTemp.captured();
            var resultMeta = inspection.inspect(result.path());
            if (resultMeta.hasSignature() || resultMeta.pageCount() != metadata.pageCount()) {
                throw PdfInspection.invalid();
            }
            boolean resultCached = cacheStore.put(result);
            log.info("pdf_op action=TEXT_EDIT result=SUCCEEDED traceId={} bytes={} pages={} changes={} erased={} "
                    + "covered={} drawn={} coverFallback={} fontFallback={} cacheHit={} cached={} durationMs={}",
                    traceId, result.size(), resultMeta.pageCount(), changes == null ? 0 : changes.size(),
                    outcome.erased(), outcome.covered(), outcome.drawn(), outcome.coverFallback(),
                    outcome.fontFallback(), lease.fromCache(), resultCached, elapsedMs(started));
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("X-Pdf-Text-Erased", Integer.toString(outcome.erased()));
            headers.put("X-Pdf-Text-Covered", Integer.toString(outcome.covered()));
            headers.put("X-Pdf-Text-Drawn", Integer.toString(outcome.drawn()));
            headers.put("X-Pdf-Text-Cover-Fallback", Boolean.toString(outcome.coverFallback()));
            headers.put("X-Pdf-Text-Font-Fallback", Boolean.toString(outcome.fontFallback()));
            consumer.accept(new BinaryResult(suffixedName(input.filename(), "edited"), result.sha256(),
                    result.size(), resultMeta.pageCount(), null, () -> Files.newInputStream(result.path()),
                    headers, resultCached, lease.fromCache()));
        }
    }

    public void sign(PdfInput input, SigningService.PlacementInput placement,
            UUID traceId, PdfConsumer consumer) throws IOException {
        requireWrites();
        long started = System.nanoTime();
        try (var lease = acquireSource(input); var targetTemp = workspace.allocate()) {
            var source = lease.captured();
            var metadata = inspection.inspect(source.path());
            lease.cacheIfUploaded(cacheStore);
            var signed = signing.sign(source, metadata, targetTemp, placement, traceId);
            boolean resultCached = cacheStore.put(signed.captured());
            log.info("pdf_op action=SIGN result=SUCCEEDED traceId={} bytes={} pages={} placement={} cacheHit={} "
                    + "cached={} durationMs={}",
                    traceId, signed.captured().size(), signed.pageCount(), placement != null,
                    lease.fromCache(), resultCached, elapsedMs(started));
            consumer.accept(new BinaryResult(suffixedName(input.filename(), "signed"), signed.captured().sha256(),
                    signed.captured().size(), signed.pageCount(), SigningService.VerificationState.VERIFIED,
                    () -> Files.newInputStream(signed.captured().path()), Map.of(), resultCached, lease.fromCache()));
        }
    }

    public void mockStamp(PdfInput input, MockStampService.StampOptions options,
            byte[] sealImage, UUID traceId, PdfConsumer consumer) throws IOException {
        requireWrites();
        long started = System.nanoTime();
        try (var lease = acquireSource(input); var targetTemp = workspace.allocate()) {
            var source = lease.captured();
            var metadata = inspection.inspect(source.path());
            lease.cacheIfUploaded(cacheStore);
            var stamped = mockStamp.stamp(source, metadata, targetTemp, options, sealImage, traceId);
            boolean resultCached = cacheStore.put(stamped.captured());
            log.info("pdf_op action=MOCK_STAMP result=SUCCEEDED traceId={} bytes={} pages={} mode={} page={} "
                    + "allPages={} cacheHit={} cached={} durationMs={}",
                    traceId, stamped.captured().size(), stamped.pageCount(), stamped.resolvedMode(),
                    stamped.targetPageNumber(), stamped.allPages(), lease.fromCache(), resultCached,
                    elapsedMs(started));
            Map<String, String> headers = Map.of(
                    "X-Pdf-Signature-Added", Boolean.toString(stamped.signatureAdded()),
                    "X-Pdf-Stamp-Mode", stamped.resolvedMode(),
                    "X-Pdf-Stamp-Page", Integer.toString(stamped.targetPageNumber()),
                    "X-Pdf-Stamp-All-Pages", Boolean.toString(stamped.allPages()));
            consumer.accept(new BinaryResult(suffixedName(input.filename(), "stamped"), stamped.captured().sha256(),
                    stamped.captured().size(), stamped.pageCount(), stamped.signatureState(),
                    () -> Files.newInputStream(stamped.captured().path()), headers, resultCached, lease.fromCache()));
        }
    }

    public SigningService.VerifyResult verify(PdfInput input, UUID traceId) throws IOException {
        long started = System.nanoTime();
        try (var lease = acquireSource(input)) {
            var captured = lease.captured();
            var metadata = inspection.inspect(captured.path());
            lease.cacheIfUploaded(cacheStore);
            var result = signing.verify(captured, metadata, traceId);
            log.info("pdf_op action=VERIFY result={} traceId={} bytes={} pages={} cacheHit={} durationMs={}",
                    result.state(), traceId, captured.size(), metadata.pageCount(), lease.fromCache(),
                    elapsedMs(started));
            return result;
        }
    }

    public StreamView extractStream(PdfInput input, UUID traceId) throws IOException {
        long started = System.nanoTime();
        try (var lease = acquireSource(input)) {
            var captured = lease.captured();
            var extracted = streamExtractor.extract(captured.path());
            lease.cacheIfUploaded(cacheStore);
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
        try (var lease = acquireSource(input)) {
            var captured = lease.captured();
            var extracted = fullRawStreamExtractor.extract(captured.path());
            lease.cacheIfUploaded(cacheStore);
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
        try (var lease = acquireSource(input)) {
            var captured = lease.captured();
            var analysis = layerAnalyzer.analyze(captured.path());
            lease.cacheIfUploaded(cacheStore);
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
        try (var lease = acquireSource(input)) {
            var captured = lease.captured();
            var profile = resourceProfiler.profile(captured.path(), captured.size());
            lease.cacheIfUploaded(cacheStore);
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
        try (var lease = acquireSource(input)) {
            var captured = lease.captured();
            var root = cosExplorer.readRoot(captured.path());
            lease.cacheIfUploaded(cacheStore);
            log.info("pdf_op action=COS_ROOT result=SUCCEEDED traceId={} objects={} pages={} cacheHit={} durationMs={}",
                    traceId, root.objectCount(), root.pages().size(), lease.fromCache(), elapsedMs(started));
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
                    lease.fromCache());
        }
    }

    public CosNodeView cosNode(PdfInput input, int objNum, int genNum, boolean includeStream, UUID traceId)
            throws IOException {
        long started = System.nanoTime();
        try (var lease = acquireSource(input)) {
            var captured = lease.captured();
            var node = cosExplorer.readNode(captured.path(), objNum, genNum, includeStream);
            lease.cacheIfUploaded(cacheStore);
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
        try (var lease = acquireSource(input)) {
            var captured = lease.captured();
            var report = preflightService.check(captured.path(), captured.size());
            lease.cacheIfUploaded(cacheStore);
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
        try (var lease = acquireSource(input)) {
            var captured = lease.captured();
            var extracted = xfaExtractor.extract(captured.path());
            lease.cacheIfUploaded(cacheStore);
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

    public void editXfaTemplate(PdfInput input,
            List<PdfXfaTemplateEditor.BindingChange> changes, UUID traceId, PdfConsumer consumer) throws IOException {
        requireWrites();
        long started = System.nanoTime();
        try (var lease = acquireSource(input); var targetTemp = workspace.allocate()) {
            var source = lease.captured();
            var metadata = inspection.inspect(source.path());
            if (metadata.hasSignature()
                    || (metadata.format() != PdfInspection.Format.XFA
                            && metadata.format() != PdfInspection.Format.HYBRID_XFA)) {
                throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_READ_ONLY",
                        "This XFA template cannot be modified.");
            }
            lease.cacheIfUploaded(cacheStore);
            try (OutputStream out = targetTemp.open()) {
                xfaTemplateEditor.apply(source.path(), out, changes);
            }
            var result = targetTemp.captured();
            var resultMeta = inspection.inspect(result.path());
            if (resultMeta.hasSignature() || resultMeta.format() != metadata.format()
                    || resultMeta.pageCount() != metadata.pageCount()) {
                throw PdfInspection.invalid();
            }
            xfaTemplateEditor.confirm(result.path(), changes);
            boolean resultCached = cacheStore.put(result);

            log.info("pdf_op action=XFA_TEMPLATE_EDIT result=SUCCEEDED traceId={} bytes={} pages={} changes={} "
                    + "cacheHit={} cached={} durationMs={}",
                    traceId, result.size(), resultMeta.pageCount(), changes == null ? 0 : changes.size(),
                    lease.fromCache(), resultCached, elapsedMs(started));
            consumer.accept(new BinaryResult(suffixedName(input.filename(), "template"), result.sha256(),
                    result.size(), resultMeta.pageCount(), null, () -> Files.newInputStream(result.path()),
                    Map.of(), resultCached, lease.fromCache()));
        }
    }

    public void transform(
            PdfInput input,
            PdfDocumentTransformService.TransformOptions options,
            UUID traceId,
            PdfConsumer consumer) throws IOException {
        requireWrites();
        long started = System.nanoTime();
        try (var lease = acquireSource(input); var targetTemp = workspace.allocate()) {
            var source = lease.captured();
            var metadata = inspection.inspect(source.path());
            lease.cacheIfUploaded(cacheStore);
            try (OutputStream out = targetTemp.open()) {
                transformService.transform(source.path(), metadata, out, options);
            }
            var result = targetTemp.captured();
            var resultMeta = inspection.inspect(result.path());
            if (resultMeta.pageCount() != metadata.pageCount()) {
                throw PdfInspection.invalid();
            }
            transformService.confirm(result.path(), options);
            boolean resultCached = cacheStore.put(result);
            String suffix = options != null && options.flattenForm() ? "flattened" : "sanitized";
            log.info("pdf_op action=TRANSFORM result=SUCCEEDED traceId={} bytes={} pages={} flatten={} "
                    + "cacheHit={} cached={} durationMs={}",
                    traceId, result.size(), resultMeta.pageCount(), options != null && options.flattenForm(),
                    lease.fromCache(), resultCached, elapsedMs(started));
            consumer.accept(new BinaryResult(suffixedName(input.filename(), suffix), result.sha256(),
                    result.size(), resultMeta.pageCount(), null, () -> Files.newInputStream(result.path()),
                    Map.of(), resultCached, lease.fromCache()));
        }
    }

    public void operatePages(
            PdfInput input,
            PdfPageSurgeryService.PageOperateRequest request,
            UUID traceId,
            PdfConsumer consumer) throws IOException {
        requireWrites();
        long started = System.nanoTime();
        try (var lease = acquireSource(input); var targetTemp = workspace.allocate()) {
            var source = lease.captured();
            var metadata = inspection.inspect(source.path());
            lease.cacheIfUploaded(cacheStore);
            PdfPageSurgeryService.ExpectedPages expected;
            try (OutputStream out = targetTemp.open()) {
                expected = pageSurgeryService.operate(source.path(), metadata, out, request);
            }
            var result = targetTemp.captured();
            pageSurgeryService.confirm(result.path(), expected);
            var resultMeta = inspection.inspect(result.path());
            boolean resultCached = cacheStore.put(result);
            log.info("pdf_op action=PAGE_SURGERY result=SUCCEEDED traceId={} bytes={} srcPages={} dstPages={} "
                    + "cacheHit={} cached={} durationMs={}",
                    traceId, result.size(), metadata.pageCount(), resultMeta.pageCount(),
                    lease.fromCache(), resultCached, elapsedMs(started));
            consumer.accept(new BinaryResult(suffixedName(input.filename(), "pages"), result.sha256(),
                    result.size(), resultMeta.pageCount(), null, () -> Files.newInputStream(result.path()),
                    Map.of(), resultCached, lease.fromCache()));
        }
    }

    public void mergePages(List<PdfInput> inputs, UUID traceId, PdfConsumer consumer) throws IOException {
        requireWrites();
        if (inputs == null || inputs.size() < 2 || inputs.size() > 10) {
            throw ApiProblem.badRequest("Provide between 2 and 10 PDF files to merge.");
        }
        long started = System.nanoTime();
        long maxTotalBytes = properties.limits().maxUploadBytes();
        long totalBytes = 0L;
        List<SourceLease> leases = new java.util.ArrayList<>(inputs.size());
        try (var targetTemp = workspace.allocate()) {
            List<java.nio.file.Path> paths = new java.util.ArrayList<>(inputs.size());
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
            PdfPageSurgeryService.ExpectedPages expected;
            try (OutputStream out = targetTemp.open()) {
                expected = pageSurgeryService.merge(paths, out);
            }
            var result = targetTemp.captured();
            pageSurgeryService.confirm(result.path(), expected);
            var resultMeta = inspection.inspect(result.path());
            boolean resultCached = cacheStore.put(result);
            log.info("pdf_op action=MERGE result=SUCCEEDED traceId={} files={} bytes={} pages={} cached={} "
                    + "durationMs={}",
                    traceId, inputs.size(), result.size(), resultMeta.pageCount(),
                    resultCached, elapsedMs(started));
            consumer.accept(new BinaryResult("merged-sample.pdf", result.sha256(),
                    result.size(), resultMeta.pageCount(), null, () -> Files.newInputStream(result.path()),
                    Map.of(), resultCached, false));
        } finally {
            for (SourceLease lease : leases) {
                try {
                    lease.close();
                } catch (IOException ignored) {
                    // Best-effort cleanup
                }
            }
        }
    }

    private SourceLease acquireSource(PdfInput input) throws IOException {
        Objects.requireNonNull(input, "PdfInput is required");
        if (input.stream() != null) {
            var temp = workspace.allocate();
            try {
                var captured = temp.capture(input.stream());
                return new SourceLease(temp, null, captured, false);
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
        return new SourceLease(null, cached, cached.captured(), true);
    }

    private void requireWrites() {
        if (!properties.features().writeEnabled()) {
            throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "WRITE_DISABLED", "PDF writes are disabled.");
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

    private static String suffixedName(String original, String suffix) {
        String base = displayName(original);
        if (base.toLowerCase().endsWith(".pdf") && base.length() > 4) {
            return base.substring(0, base.length() - 4) + "-" + suffix + ".pdf";
        }
        return base + "-" + suffix + ".pdf";
    }

    public record PdfInput(String filename, InputStream stream, String cacheKey) {
        public static PdfInput uploaded(String filename, InputStream stream) {
            return new PdfInput(filename, Objects.requireNonNull(stream, "PDF input stream is required"), null);
        }

        public static PdfInput cached(String filename, String cacheKey) {
            return new PdfInput(filename, null, cacheKey);
        }
    }

    private static final class SourceLease implements AutoCloseable {
        private final PdfTempWorkspace.TempFile tempFile;
        private final PdfCacheStore.CachedFile cachedFile;
        private final PdfTempWorkspace.Captured captured;
        private final boolean fromCache;

        private SourceLease(PdfTempWorkspace.TempFile tempFile, PdfCacheStore.CachedFile cachedFile,
                PdfTempWorkspace.Captured captured, boolean fromCache) {
            this.tempFile = tempFile;
            this.cachedFile = cachedFile;
            this.captured = captured;
            this.fromCache = fromCache;
        }

        private PdfTempWorkspace.Captured captured() {
            return captured;
        }

        private boolean fromCache() {
            return fromCache;
        }

        private boolean cacheIfUploaded(PdfBrowserCache cacheStore) {
            if (fromCache) {
                return true;
            }
            return cacheStore.put(captured);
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
