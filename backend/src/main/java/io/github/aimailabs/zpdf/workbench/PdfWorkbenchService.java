package io.github.aimailabs.zpdf.workbench;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.github.aimailabs.zpdf.error.ApiProblem;
import io.github.aimailabs.zpdf.pdf.PdfContentStreamExtractor;
import io.github.aimailabs.zpdf.pdf.PdfFields;
import io.github.aimailabs.zpdf.pdf.PdfInspection;
import io.github.aimailabs.zpdf.pdf.PdfTempWorkspace;
import io.github.aimailabs.zpdf.pdf.PdfXfaExtractor;
import io.github.aimailabs.zpdf.pdf.PdfXfaTemplateEditor;
import io.github.aimailabs.zpdf.signing.MockStampService;
import io.github.aimailabs.zpdf.signing.SigningService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 无状态 PDF 工作台核心编排服务：只负责临时解析、编辑写回、同步签章与验签，不持久化任何 PDF 或元数据。
 */
@Service
public class PdfWorkbenchService {
    private static final Logger log = LoggerFactory.getLogger(PdfWorkbenchService.class);

    private final PdfTempWorkspace workspace;
    private final PdfInspection inspection;
    private final PdfFields fields;
    private final PdfContentStreamExtractor streamExtractor;
    private final PdfXfaExtractor xfaExtractor;
    private final PdfXfaTemplateEditor xfaTemplateEditor;
    private final SigningService signing;
    private final MockStampService mockStamp;
    private final WorkbenchProperties properties;

    public PdfWorkbenchService(PdfTempWorkspace workspace, PdfInspection inspection, PdfFields fields,
            PdfContentStreamExtractor streamExtractor, PdfXfaExtractor xfaExtractor,
            PdfXfaTemplateEditor xfaTemplateEditor, SigningService signing,
            MockStampService mockStamp, WorkbenchProperties properties) {
        this.workspace = workspace;
        this.inspection = inspection;
        this.fields = fields;
        this.streamExtractor = streamExtractor;
        this.xfaExtractor = xfaExtractor;
        this.xfaTemplateEditor = xfaTemplateEditor;
        this.signing = signing;
        this.mockStamp = mockStamp;
        this.properties = properties;
    }

    public InspectView inspect(String originalFilename, InputStream input, UUID traceId) throws IOException {
        long started = System.nanoTime();
        try (var temp = workspace.allocate()) {
            var captured = temp.capture(input);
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
            log.info("pdf_op action=INSPECT result=SUCCEEDED traceId={} bytes={} pages={} format={} editable={} "
                    + "reason={} fields={} durationMs={}",
                    traceId, captured.size(), metadata.pageCount(), metadata.format(), editable,
                    reason == null ? "-" : reason, fieldList.size(), elapsedMs(started));
            return new InspectView(displayName(originalFilename), captured.sha256(), captured.size(),
                    metadata.pageCount(), metadata.format(), metadata.hasSignature(), editable, reason,
                    fieldList, warnings, capabilities);
        }
    }

    public void edit(String originalFilename, InputStream input, List<PdfFields.Change> changes, UUID traceId,
            PdfConsumer consumer) throws IOException {
        requireWrites();
        long started = System.nanoTime();
        try (var sourceTemp = workspace.allocate(); var targetTemp = workspace.allocate()) {
            var source = sourceTemp.capture(input);
            var metadata = inspection.inspect(source.path());
            if (metadata.hasSignature() || metadata.format() != PdfInspection.Format.ACROFORM) {
                throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_READ_ONLY", "This PDF cannot be edited.");
            }
            java.util.Map<String, Object> expected;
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

            log.info("pdf_op action=EDIT result=SUCCEEDED traceId={} bytes={} pages={} changes={} durationMs={}",
                    traceId, result.size(), resultMeta.pageCount(), changes == null ? 0 : changes.size(),
                    elapsedMs(started));
            consumer.accept(new BinaryResult(suffixedName(originalFilename, "edited"), result.sha256(),
                    result.size(), resultMeta.pageCount(), null, () -> Files.newInputStream(result.path())));
        }
    }

    public void sign(String originalFilename, InputStream input, SigningService.PlacementInput placement,
            UUID traceId, PdfConsumer consumer) throws IOException {
        requireWrites();
        long started = System.nanoTime();
        try (var sourceTemp = workspace.allocate(); var targetTemp = workspace.allocate()) {
            var source = sourceTemp.capture(input);
            var metadata = inspection.inspect(source.path());
            var signed = signing.sign(source, metadata, targetTemp, placement, traceId);
            log.info("pdf_op action=SIGN result=SUCCEEDED traceId={} bytes={} pages={} placement={} durationMs={}",
                    traceId, signed.captured().size(), signed.pageCount(), placement != null, elapsedMs(started));
            consumer.accept(new BinaryResult(suffixedName(originalFilename, "signed"), signed.captured().sha256(),
                    signed.captured().size(), signed.pageCount(), SigningService.VerificationState.VERIFIED,
                    () -> Files.newInputStream(signed.captured().path())));
        }
    }

    public void mockStamp(String originalFilename, InputStream input, MockStampService.StampOptions options,
            byte[] sealImage, UUID traceId, PdfConsumer consumer) throws IOException {
        requireWrites();
        long started = System.nanoTime();
        try (var sourceTemp = workspace.allocate(); var targetTemp = workspace.allocate()) {
            var source = sourceTemp.capture(input);
            var metadata = inspection.inspect(source.path());
            var stamped = mockStamp.stamp(source, metadata, targetTemp, options, sealImage, traceId);
            log.info("pdf_op action=MOCK_STAMP result=SUCCEEDED traceId={} bytes={} pages={} mode={} page={} "
                    + "allPages={} durationMs={}",
                    traceId, stamped.captured().size(), stamped.pageCount(), stamped.resolvedMode(),
                    stamped.targetPageNumber(), stamped.allPages(), elapsedMs(started));
            Map<String, String> headers = Map.of(
                    "X-Pdf-Stamp-Mode", stamped.resolvedMode(),
                    "X-Pdf-Stamp-Page", Integer.toString(stamped.targetPageNumber()),
                    "X-Pdf-Stamp-All-Pages", Boolean.toString(stamped.allPages()));
            consumer.accept(new BinaryResult(suffixedName(originalFilename, "stamped"), stamped.captured().sha256(),
                    stamped.captured().size(), stamped.pageCount(), stamped.signatureState(),
                    () -> Files.newInputStream(stamped.captured().path()), headers));
        }
    }

    public SigningService.VerifyResult verify(InputStream input, UUID traceId) throws IOException {
        long started = System.nanoTime();
        try (var temp = workspace.allocate()) {
            var captured = temp.capture(input);
            var metadata = inspection.inspect(captured.path());
            var result = signing.verify(captured, metadata, traceId);
            log.info("pdf_op action=VERIFY result={} traceId={} bytes={} pages={} durationMs={}",
                    result.state(), traceId, captured.size(), metadata.pageCount(), elapsedMs(started));
            return result;
        }
    }

    public StreamView extractStream(InputStream input, UUID traceId) throws IOException {
        long started = System.nanoTime();
        try (var temp = workspace.allocate()) {
            var captured = temp.capture(input);
            var extracted = streamExtractor.extract(captured.path());
            log.info("pdf_op action=STREAM result=SUCCEEDED traceId={} bytes={} pages={} events={} truncated={} durationMs={}",
                    traceId, captured.size(), extracted.pageCount(), extracted.totalEvents(),
                    extracted.eventsTruncated(), elapsedMs(started));
            return new StreamView(captured.sha256(), extracted.pageCount(), extracted.totalEvents(),
                    extracted.eventsTruncated(), extracted.pages());
        }
    }

    public XfaView extractXfa(InputStream input, UUID traceId) throws IOException {
        long started = System.nanoTime();
        try (var temp = workspace.allocate()) {
            var captured = temp.capture(input);
            var extracted = xfaExtractor.extract(captured.path());
            log.info("pdf_op action=XFA result=SUCCEEDED traceId={} bytes={} present={} packets={} entries={} templateFields={} truncated={} durationMs={}",
                    traceId, captured.size(), extracted.present(), extracted.packets().size(),
                    extracted.entries().size(), extracted.templateFields().size(),
                    extracted.dataXmlTruncated() || extracted.entriesTruncated() || extracted.templateFieldsTruncated(),
                    elapsedMs(started));
            return new XfaView(captured.sha256(), extracted.present(), extracted.dataRoot(), extracted.dataXml(),
                    extracted.dataXmlTruncated(), extracted.entries(), extracted.entriesTruncated(),
                    extracted.packets(), extracted.templateEditable(), extracted.templateFields(),
                    extracted.templateFieldsTruncated());
        }
    }

    public void editXfaTemplate(String originalFilename, InputStream input,
            List<PdfXfaTemplateEditor.BindingChange> changes, UUID traceId, PdfConsumer consumer) throws IOException {
        requireWrites();
        long started = System.nanoTime();
        try (var sourceTemp = workspace.allocate(); var targetTemp = workspace.allocate()) {
            var source = sourceTemp.capture(input);
            var metadata = inspection.inspect(source.path());
            if (metadata.hasSignature()
                    || (metadata.format() != PdfInspection.Format.XFA
                            && metadata.format() != PdfInspection.Format.HYBRID_XFA)) {
                throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_READ_ONLY",
                        "This XFA template cannot be modified.");
            }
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

            log.info("pdf_op action=XFA_TEMPLATE_EDIT result=SUCCEEDED traceId={} bytes={} pages={} changes={} durationMs={}",
                    traceId, result.size(), resultMeta.pageCount(), changes == null ? 0 : changes.size(),
                    elapsedMs(started));
            consumer.accept(new BinaryResult(suffixedName(originalFilename, "template"), result.sha256(),
                    result.size(), resultMeta.pageCount(), null, () -> Files.newInputStream(result.path())));
        }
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

    public static String displayName(String name) {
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
            Map<String, String> extraHeaders) {
        public BinaryResult(String filename, String sha256, long byteLength, int pageCount,
                SigningService.VerificationState signatureState, StreamSupplier content) {
            this(filename, sha256, byteLength, pageCount, signatureState, content, Map.of());
        }
    }

    public record Capabilities(boolean canEdit, boolean canSign, boolean canPlaceSignature, boolean canVerify) {
    }

    public record InspectView(String name, String sha256, long byteLength, int pageCount, PdfInspection.Format format,
            boolean hasSignature, boolean editable, String reason, List<PdfFields.Field> fields, List<String> warnings,
            Capabilities capabilities) {
    }

    public record StreamView(String sha256, int pageCount, int totalEvents, boolean eventsTruncated,
            List<PdfContentStreamExtractor.PageStream> pages) {
    }

    public record XfaView(String sha256, boolean present, String dataRoot, String dataXml, boolean dataXmlTruncated,
            List<PdfXfaExtractor.XfaEntry> entries, boolean entriesTruncated, List<PdfXfaExtractor.XfaPacket> packets,
            boolean templateEditable, List<PdfXfaExtractor.XfaTemplateField> templateFields,
            boolean templateFieldsTruncated) {
    }
}
