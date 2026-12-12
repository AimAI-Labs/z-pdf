package io.github.aimailabs.zpdf.pdf;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.itextpdf.io.source.GetBufferedRandomAccessSource;
import com.itextpdf.io.source.RandomAccessSourceFactory;
import com.itextpdf.kernel.exceptions.BadPasswordException;
import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.MemoryLimitsAwareHandler;
import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfDocumentInfo;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfObject;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.PdfStream;
import com.itextpdf.kernel.pdf.PdfString;
import com.itextpdf.kernel.pdf.PdfVersion;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.kernel.pdf.ReaderProperties;
import com.itextpdf.kernel.pdf.StampingProperties;
import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.github.aimailabs.zpdf.error.ApiProblem;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class PdfInspection {
    private static final Logger log = LoggerFactory.getLogger(PdfInspection.class);
    private static final int MAX_FORM_NODES = 5_000;
    private static final int HEADER_PROBE_BYTES = 1024;
    private static final int MAX_METADATA_CHARS = 512;
    private static final PdfName USAGE_RIGHTS = new PdfName("UR");
    private static final PdfName EXTENSIONS = new PdfName("Extensions");
    private static final PdfName EXTENSION_LEVEL = new PdfName("ExtensionLevel");
    private static final PdfName MARK_INFO = new PdfName("MarkInfo");
    private static final PdfName MARKED = new PdfName("Marked");
    private static final PdfName LANG = new PdfName("Lang");
    private static final PdfName OUTLINES = new PdfName("Outlines");
    private static final PdfName OC_PROPERTIES = new PdfName("OCProperties");
    private static final Pattern HEADER_VERSION_PATTERN = Pattern.compile("%PDF-(\\d+\\.\\d+)");
    private static final Pattern XFA_TEMPLATE_VERSION_PATTERN =
            Pattern.compile("xfa-template/(\\d+\\.\\d+)");
    private static final Pattern XMP_PDFA_PART_ATTR = Pattern.compile("pdfaid:part=[\"']([^\"']+)[\"']");
    private static final Pattern XMP_PDFA_PART_ELEM = Pattern.compile("<pdfaid:part>\\s*([^<\\s]+)\\s*</pdfaid:part>");
    private static final Pattern XMP_PDFA_CONF_ATTR =
            Pattern.compile("pdfaid:conformance=[\"']([^\"']+)[\"']");
    private static final Pattern XMP_PDFA_CONF_ELEM =
            Pattern.compile("<pdfaid:conformance>\\s*([^<\\s]+)\\s*</pdfaid:conformance>");
    private static final Pattern XMP_PDFUA_PART_ATTR = Pattern.compile("pdfuaid:part=[\"']([^\"']+)[\"']");
    private static final Pattern XMP_PDFUA_PART_ELEM = Pattern.compile("<pdfuaid:part>\\s*([^<\\s]+)\\s*</pdfuaid:part>");
    private static final Pattern XMP_PDFX_ATTR = Pattern.compile("GTS_PDFXVersion=[\"']([^\"']+)[\"']");
    private static final Pattern XMP_PDFX_ELEM =
            Pattern.compile("<[^>]*GTS_PDFXVersion[^>]*>\\s*([^<]+?)\\s*</");
    private final int maxPages;
    private final Semaphore slots;
    private final long parseTimeNanos;
    private final Timer processingTime;

    public PdfInspection(WorkbenchProperties properties, MeterRegistry meters) {
        maxPages = properties.limits().maxPages();
        int concurrency = properties.limits().maxConcurrentParse();
        if (maxPages < 1 || concurrency < 1) {
            throw new IllegalStateException("PDF page and concurrency limits must be positive");
        }
        slots = new Semaphore(concurrency);
        parseTimeNanos = properties.limits().parseTimeout().toNanos();
        if (parseTimeNanos < 1) {
            throw new IllegalStateException("The PDF processing time limit must be positive");
        }
        meters.gauge("zpdf.pdf.processing.active", slots, semaphore -> concurrency - semaphore.availablePermits());
        processingTime = meters.timer("zpdf.pdf.processing");
        log.info("pdf_limits maxPages={} maxConcurrentParse={} parseTimeoutNanos={}", maxPages, concurrency,
                parseTimeNanos);
    }

    public enum Format {
        ACROFORM, XFA, HYBRID_XFA, PLAIN
    }

    public record VersionInfo(
            String effectiveVersion,
            String headerVersion,
            String catalogVersion,
            String standardLabel,
            List<String> extensions,
            String conformance,
            String xfaVersion,
            String producer,
            String creator,
            String crossRefType,
            boolean linearized,
            String title,
            String author,
            String subject,
            String keywords,
            String creationDate,
            String modDate,
            String trapped,
            String language,
            boolean tagged,
            boolean hasXmpMetadata,
            boolean hasOutlines,
            boolean hasOptionalContent,
            int objectCount) {
        public VersionInfo {
            extensions = extensions == null ? List.of() : List.copyOf(extensions);
        }
    }

    public record PageGeometry(
            int pageNumber,
            int rotation,
            double[] mediaBox,
            double[] cropBox,
            double[] trimBox,
            double[] bleedBox,
            double[] artBox) {
    }

    public record Metadata(
            int pageCount,
            Format format,
            boolean hasSignature,
            VersionInfo versionInfo,
            List<PageGeometry> pages) {
        public Metadata {
            pages = pages == null ? List.of() : List.copyOf(pages);
        }

        public Metadata(int pageCount, Format format, boolean hasSignature) {
            this(pageCount, format, hasSignature, null, List.of());
        }

        public Metadata(int pageCount, Format format, boolean hasSignature, VersionInfo versionInfo) {
            this(pageCount, format, hasSignature, versionInfo, List.of());
        }
    }

    public Metadata inspect(Path path) {
        return inspect(path, (document, metadata) -> metadata);
    }

    /** Read additional details from the same validated document, within the original parse budget. */
    public <T> T inspect(Path path, BiFunction<PdfDocument, Metadata, T> details) {
        HeaderProbe headerProbe = probeHeader(path);
        return read(path, (document, checkDeadline) -> {
            var catalog = document.getCatalog().getPdfObject();
            var form = catalog.getAsDictionary(PdfName.AcroForm);
            var fields = form == null ? null : form.getAsArray(PdfName.Fields);
            var permissions = catalog.getAsDictionary(PdfName.Perms);
            boolean signed = permissions != null && (permissions.containsKey(PdfName.DocMDP)
                    || permissions.containsKey(PdfName.UR3) || permissions.containsKey(USAGE_RIGHTS));
            boolean widgets = false;

            if (fields != null) {
                Set<PdfDictionary> seen = new HashSet<>();
                var stack = new ArrayDeque<FormNode>();
                enqueue(fields, null, null, 0, stack, 0);
                while (!stack.isEmpty()) {
                    FormNode node = stack.pop();
                    var field = node.dictionary();
                    if (!seen.add(field)) {
                        throw invalid();
                    }
                    PdfName type = field.getAsName(PdfName.FT);
                    if (type == null) {
                        type = node.inheritedType();
                    }
                    var value = field.get(PdfName.V);
                    signed |= (PdfName.Sig.equals(type) && value != null && !value.isNull())
                            || (value instanceof PdfDictionary signature && signature.containsKey(PdfName.ByteRange));
                    widgets |= PdfName.Widget.equals(field.getAsName(PdfName.Subtype));
                    PdfArray children = field.getAsArray(PdfName.Kids);
                    if (children != null) {
                        enqueue(children, field, type, node.depth() + 1, stack, seen.size());
                    }
                }
            }

            Format format;
            if (form != null && form.containsKey(PdfName.XFA)) {
                format = widgets ? Format.HYBRID_XFA : Format.XFA;
            } else {
                format = fields == null || fields.isEmpty() ? Format.PLAIN : Format.ACROFORM;
            }
            VersionInfo versionInfo = extractVersionInfo(document, catalog, form, headerProbe);
            List<PageGeometry> pages = extractPageGeometries(document);
            checkDeadline.run();
            if (document.getReader().hasFixedXref()) {
                throw invalidXref();
            }
            return details.apply(document, new Metadata(document.getNumberOfPages(), format, signed, versionInfo, pages));
        });
    }

    private static List<PageGeometry> extractPageGeometries(PdfDocument document) {
        int count = document.getNumberOfPages();
        List<PageGeometry> pages = new ArrayList<>(count);
        for (int index = 1; index <= count; index++) {
            PdfPage page = document.getPage(index);
            PdfDictionary dict = page.getPdfObject();
            double[] mediaBox = toBoxArray(page.getMediaBox());
            double[] cropBox = toBoxArray(page.getCropBox());
            double[] trimBox = dict != null && dict.containsKey(PdfName.TrimBox)
                    ? toBoxArray(page.getTrimBox())
                    : null;
            double[] bleedBox = dict != null && dict.containsKey(PdfName.BleedBox)
                    ? toBoxArray(page.getBleedBox())
                    : null;
            double[] artBox = dict != null && dict.containsKey(PdfName.ArtBox)
                    ? toBoxArray(page.getArtBox())
                    : null;
            pages.add(new PageGeometry(
                    index,
                    page.getRotation(),
                    mediaBox,
                    cropBox,
                    trimBox,
                    bleedBox,
                    artBox));
        }
        return List.copyOf(pages);
    }

    private static double[] toBoxArray(Rectangle rect) {
        if (rect == null) {
            return null;
        }
        return new double[] {
                roundPt(rect.getLeft()),
                roundPt(rect.getBottom()),
                roundPt(rect.getRight()),
                roundPt(rect.getTop())
        };
    }

    private static double roundPt(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private record HeaderProbe(String headerVersion, boolean linearized) {
    }

    private static HeaderProbe probeHeader(Path path) {
        if (path == null) {
            return new HeaderProbe(null, false);
        }
        try (InputStream in = Files.newInputStream(path)) {
            byte[] buf = in.readNBytes(HEADER_PROBE_BYTES);
            String head = new String(buf, StandardCharsets.ISO_8859_1);
            Matcher versionMatcher = HEADER_VERSION_PATTERN.matcher(head);
            String headerVersion = versionMatcher.find() ? versionMatcher.group(1) : null;
            boolean linearized = head.contains("/Linearized");
            return new HeaderProbe(headerVersion, linearized);
        } catch (IOException | RuntimeException ignored) {
            return new HeaderProbe(null, false);
        }
    }

    private static VersionInfo extractVersionInfo(
            PdfDocument document,
            PdfDictionary catalog,
            PdfDictionary form,
            HeaderProbe headerProbe) {
        PdfName catalogVerName = catalog.getAsName(PdfName.Version);
        String catalogVersion = cleanVersionNumber(catalogVerName == null ? null : catalogVerName.getValue());
        PdfVersion docPdfVersion = document.getPdfVersion();
        String effectiveVersion = cleanVersionNumber(docPdfVersion == null ? null : docPdfVersion.toString());
        if (effectiveVersion == null) {
            effectiveVersion = catalogVersion != null ? catalogVersion : headerProbe.headerVersion();
        }
        String standardLabel = resolveStandardLabel(effectiveVersion);
        List<String> extensions = extractExtensions(catalog);
        byte[] xmpBytes = readXmpBytes(document);
        boolean hasXmpMetadata = xmpBytes != null && xmpBytes.length > 0;
        String conformance = extractConformance(document, xmpBytes);
        String xfaVersion = extractXfaVersion(form);

        PdfDocumentInfo info = document.getDocumentInfo();
        String producer = cleanMetaString(info == null ? null : info.getProducer());
        String creator = cleanMetaString(info == null ? null : info.getCreator());
        String title = cleanMetaString(info == null ? null : info.getTitle());
        String author = cleanMetaString(info == null ? null : info.getAuthor());
        String subject = cleanMetaString(info == null ? null : info.getSubject());
        String keywords = cleanMetaString(info == null ? null : info.getKeywords());
        String creationDate = cleanMetaString(info == null ? null : info.getMoreInfo("CreationDate"));
        String modDate = cleanMetaString(info == null ? null : info.getMoreInfo("ModDate"));
        PdfName trappedName = info == null ? null : info.getTrapped();
        String trapped = cleanMetaString(trappedName == null ? null : trappedName.getValue());
        if (trapped == null && info != null) {
            trapped = cleanMetaString(info.getMoreInfo("Trapped"));
        }

        PdfString langStr = catalog.getAsString(LANG);
        String language = cleanMetaString(langStr == null ? null : langStr.toUnicodeString());
        PdfDictionary markInfo = catalog.getAsDictionary(MARK_INFO);
        var marked = markInfo == null ? null : markInfo.getAsBoolean(MARKED);
        boolean tagged = marked != null && marked.getValue();
        boolean hasOutlines = catalog.containsKey(OUTLINES);
        boolean hasOptionalContent = catalog.containsKey(OC_PROPERTIES);
        int objectCount = 0;
        try {
            objectCount = Math.max(0, document.getNumberOfPdfObjects());
        } catch (RuntimeException ignored) {
            objectCount = 0;
        }
        String crossRefType = resolveCrossRefType(document);

        return new VersionInfo(
                effectiveVersion,
                headerProbe.headerVersion(),
                catalogVersion,
                standardLabel,
                extensions,
                conformance,
                xfaVersion,
                producer,
                creator,
                crossRefType,
                headerProbe.linearized(),
                title,
                author,
                subject,
                keywords,
                creationDate,
                modDate,
                trapped,
                language,
                tagged,
                hasXmpMetadata,
                hasOutlines,
                hasOptionalContent,
                objectCount);
    }

    private static String cleanVersionNumber(String raw) {
        if (raw == null) {
            return null;
        }
        String cleaned = raw.strip();
        if (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1);
        }
        if (cleaned.startsWith("PDF-")) {
            cleaned = cleaned.substring(4);
        }
        return cleaned.isEmpty() ? null : cleaned;
    }

    private static String resolveStandardLabel(String version) {
        if (version == null) {
            return null;
        }
        return switch (version) {
            case "1.7" -> "ISO 32000-1";
            case "2.0" -> "ISO 32000-2";
            case "1.0", "1.1", "1.2", "1.3", "1.4", "1.5", "1.6" -> "PDF Reference " + version;
            default -> "PDF " + version;
        };
    }

    private static List<String> extractExtensions(PdfDictionary catalog) {
        PdfDictionary extDict = catalog.getAsDictionary(EXTENSIONS);
        if (extDict == null || extDict.isEmpty()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (PdfName key : extDict.keySet()) {
            PdfDictionary detail = extDict.getAsDictionary(key);
            if (detail == null) {
                continue;
            }
            var level = detail.getAsNumber(EXTENSION_LEVEL);
            var base = detail.getAsName(PdfName.BaseVersion);
            StringBuilder label = new StringBuilder(key.getValue());
            if (level != null) {
                label.append(" Ext.").append(level.intValue());
            } else if (base != null) {
                String baseVer = cleanVersionNumber(base.getValue());
                if (baseVer != null) {
                    label.append(" (").append(baseVer).append(')');
                }
            }
            result.add(label.toString());
        }
        return List.copyOf(result);
    }

    private static byte[] readXmpBytes(PdfDocument document) {
        try {
            return document.getXmpMetadataBytes();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static String extractConformance(PdfDocument document, byte[] xmpBytes) {
        List<String> tags = new ArrayList<>();
        String xmp = (xmpBytes == null || xmpBytes.length == 0)
                ? ""
                : new String(xmpBytes, StandardCharsets.UTF_8);

        if (!xmp.isEmpty()) {
            String pdfaPart = firstGroup(xmp, XMP_PDFA_PART_ATTR, XMP_PDFA_PART_ELEM);
            if (pdfaPart != null) {
                String pdfaConf = firstGroup(xmp, XMP_PDFA_CONF_ATTR, XMP_PDFA_CONF_ELEM);
                tags.add("PDF/A-" + pdfaPart.strip()
                        + (pdfaConf == null ? "" : pdfaConf.strip().toLowerCase(Locale.ROOT)));
            }
            String pdfuaPart = firstGroup(xmp, XMP_PDFUA_PART_ATTR, XMP_PDFUA_PART_ELEM);
            if (pdfuaPart != null) {
                tags.add("PDF/UA-" + pdfuaPart.strip());
            }
        }

        String pdfx = null;
        PdfDocumentInfo info = document.getDocumentInfo();
        if (info != null) {
            pdfx = cleanMetaString(info.getMoreInfo("GTS_PDFXVersion"));
        }
        if (pdfx == null && !xmp.isEmpty()) {
            pdfx = cleanMetaString(firstGroup(xmp, XMP_PDFX_ATTR, XMP_PDFX_ELEM));
        }
        if (pdfx != null) {
            tags.add(pdfx);
        }

        return tags.isEmpty() ? null : String.join(" · ", tags);
    }

    private static String firstGroup(String text, Pattern first, Pattern second) {
        Matcher m1 = first.matcher(text);
        if (m1.find()) {
            return m1.group(1);
        }
        Matcher m2 = second.matcher(text);
        if (m2.find()) {
            return m2.group(1);
        }
        return null;
    }

    private static String extractXfaVersion(PdfDictionary form) {
        if (form == null || !form.containsKey(PdfName.XFA)) {
            return null;
        }
        PdfObject xfaObj = form.get(PdfName.XFA, true);
        if (xfaObj instanceof PdfStream stream) {
            return matchXfaTemplateVersion(stream);
        }
        if (xfaObj instanceof PdfArray array) {
            for (int i = 0; i + 1 < array.size(); i += 2) {
                PdfString name = array.getAsString(i);
                PdfStream packet = array.getAsStream(i + 1);
                if (packet == null) {
                    continue;
                }
                if (name == null || "template".equals(name.toUnicodeString())) {
                    String ver = matchXfaTemplateVersion(packet);
                    if (ver != null) {
                        return ver;
                    }
                }
            }
        }
        return null;
    }

    private static String matchXfaTemplateVersion(PdfStream stream) {
        try {
            byte[] bytes = stream.getBytes();
            if (bytes == null || bytes.length == 0) {
                return null;
            }
            int len = Math.min(bytes.length, 4096);
            String head = new String(bytes, 0, len, StandardCharsets.UTF_8);
            Matcher matcher = XFA_TEMPLATE_VERSION_PATTERN.matcher(head);
            return matcher.find() ? "XFA " + matcher.group(1) : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static String resolveCrossRefType(PdfDocument document) {
        try {
            PdfReader reader = document.getReader();
            if (reader != null && reader.hasHybridXref()) {
                return "HYBRID";
            }
            if ((reader != null && reader.hasXrefStm())
                    || PdfName.XRef.equals(document.getTrailer().getAsName(PdfName.Type))) {
                return "XREF_STREAM";
            }
            return "XREF_TABLE";
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static String cleanMetaString(String raw) {
        if (raw == null) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        raw.codePoints()
                .filter(cp -> !Character.isISOControl(cp) && Character.getType(cp) != Character.FORMAT)
                .limit(MAX_METADATA_CHARS)
                .forEach(out::appendCodePoint);
        String cleaned = out.toString().strip();
        return cleaned.isEmpty() ? null : cleaned;
    }

    private record FormNode(PdfDictionary dictionary, PdfName inheritedType, int depth) {
    }

    private static void enqueue(PdfArray nodes, PdfDictionary parent, PdfName type, int depth,
            ArrayDeque<FormNode> stack, int visited) {
        if (depth > 64 || nodes.size() > MAX_FORM_NODES - visited - stack.size()) {
            throw invalid();
        }
        for (int index = 0; index < nodes.size(); index++) {
            PdfDictionary dictionary = nodes.getAsDictionary(index);
            if (dictionary == null || (dictionary.containsKey(PdfName.Parent)
                    && dictionary.getAsDictionary(PdfName.Parent) != parent)) {
                throw invalid();
            }
            stack.add(new FormNode(dictionary, type, depth));
        }
    }

    public <T> T read(Path path, Function<PdfDocument, T> action) {
        return read(path, (document, checkDeadline) -> action.apply(document));
    }

    <T> T read(Path path, BiFunction<PdfDocument, Runnable, T> action) {
        acquire();
        long started = System.nanoTime();
        long deadline = started + parseTimeNanos;
        try (PdfReader reader = reader(path)) {
            try (PdfDocument document = new PdfDocument(reader)) {
                checkDocument(reader, document, deadline);
                T result = action.apply(document, () -> checkTime(deadline));
                checkTime(deadline);
                if (reader.hasFixedXref()) {
                    throw invalidXref();
                }
                return result;
            } catch (RuntimeException e) {
                if (reader.isEncrypted()) {
                    throw encryptedFailure();
                }
                throw e;
            }
        } catch (BadPasswordException e) {
            throw encryptedFailure();
        } catch (ApiProblem e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            log.warn("pdf_parse result=FAILED reason=INVALID type={} durationMs={}", e.getClass().getSimpleName(),
                    elapsedMs(System.nanoTime() - started));
            log.debug("PDF parse failure detail", e);
            throw invalid();
        } finally {
            slots.release();
            processingTime.record(System.nanoTime() - started, java.util.concurrent.TimeUnit.NANOSECONDS);
        }
    }

    public void edit(Path path, OutputStream output, Consumer<PdfDocument> action) throws IOException {
        writeDocument(path, output, true, action);
    }

    public void rewrite(Path path, OutputStream output, Consumer<PdfDocument> action) throws IOException {
        writeDocument(path, output, false, action);
    }

    private void writeDocument(Path path, OutputStream output, boolean appendMode, Consumer<PdfDocument> action)
            throws IOException {
        acquire();
        long started = System.nanoTime();
        long deadline = started + parseTimeNanos;
        boolean validated = false;
        try (PdfReader reader = reader(path)) {
            var writer = new PdfWriter(output);
            try (PdfDocument document = appendMode
                    ? new PdfDocument(reader, writer, new StampingProperties().useAppendMode())
                    : new PdfDocument(reader, writer) {
                        @Override
                        protected void updateXmpMetadata() {
                            // A full rewrite must not regenerate a removed XMP stream on close.
                            if (!getCatalog().getPdfObject().containsKey(PdfName.Metadata)) {
                                setXmpMetadata((byte[]) null);
                            } else {
                                super.updateXmpMetadata();
                            }
                        }
                    }) {
                checkDocument(reader, document, deadline);
                validated = true;
                action.accept(document);
                if (reader.hasFixedXref()) {
                    throw invalidXref();
                }
            } catch (RuntimeException e) {
                if (reader.isEncrypted()) {
                    throw encryptedFailure();
                }
                throw e;
            }
            checkTime(deadline);
        } catch (BadPasswordException e) {
            throw encryptedFailure();
        } catch (ApiProblem e) {
            throw e;
        } catch (RuntimeException e) {
            for (Throwable cause = e.getCause(); cause != null; cause = cause.getCause()) {
                if (cause instanceof IOException io) {
                    log.warn("pdf_write result=FAILED reason=IO type={} durationMs={}", io.getClass().getSimpleName(),
                            elapsedMs(System.nanoTime() - started));
                    throw io;
                }
            }
            if (validated && !(e instanceof com.itextpdf.kernel.exceptions.PdfException)) {
                log.error("pdf_write result=FAILED reason=PROCESSING type={}", e.getClass().getSimpleName());
                throw new ApiProblem(HttpStatus.INTERNAL_SERVER_ERROR, "PDF_WRITE_FAILED",
                        "The PDF could not be rewritten.");
            }
            log.warn("pdf_write result=FAILED reason=INVALID type={} durationMs={}", e.getClass().getSimpleName(),
                    elapsedMs(System.nanoTime() - started));
            log.debug("PDF write failure detail", e);
            throw invalid();
        } finally {
            slots.release();
            processingTime.record(System.nanoTime() - started, java.util.concurrent.TimeUnit.NANOSECONDS);
        }
    }

    private void acquire() {
        if (!slots.tryAcquire()) {
            log.warn("pdf_parse result=REJECTED reason=CONCURRENCY_LIMIT");
            throw new ApiProblem(HttpStatus.TOO_MANY_REQUESTS, "PROCESSING_BUSY",
                    "PDF processing is busy. Try again shortly.");
        }
    }

    private PdfReader reader(Path path) throws IOException {
        var memory = new MemoryLimitsAwareHandler()
                .setMaxSizeOfSingleDecompressedPdfStream(16 * 1024 * 1024)
                .setMaxSizeOfDecompressedPdfStreamsSum(64L * 1024 * 1024);
        memory.setMaxNumberOfElementsInXrefStructure(250_000);
        return openReader(path, new ReaderProperties().setMemoryLimitsAwareHandler(memory))
                .setMemorySavingMode(true);
    }

    public static PdfReader openReader(Path path, ReaderProperties properties) throws IOException {
        var source = new GetBufferedRandomAccessSource(
                new RandomAccessSourceFactory()
                        .setForceRead(false)
                        .setUsePlainRandomAccess(true)
                        .createBestSource(path.toString()));
        try {
            return new PdfReader(source, properties);
        } catch (IOException | RuntimeException e) {
            try {
                source.close();
            } catch (IOException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
    }

    private void checkDocument(PdfReader reader, PdfDocument document, long deadline) {
        checkTime(deadline);
        if (reader.isEncrypted()) {
            throw encryptedFailure();
        }
        int pages = document.getNumberOfPages();
        if (pages < 1) {
            log.warn("pdf_parse result=FAILED reason=NO_PAGES");
            throw invalid();
        }
        if (reader.hasRebuiltXref()) {
            throw invalidXref();
        }
        if (pages > maxPages) {
            log.warn("pdf_parse result=FAILED reason=PAGE_LIMIT pages={} maxPages={}", pages, maxPages);
            throw new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "PAGE_LIMIT", "The PDF has too many pages.");
        }
        for (int page = 1; page <= pages; page++) {
            checkTime(deadline);
            var crop = document.getPage(page).getCropBox();
            if (crop == null || !Float.isFinite(crop.getWidth()) || !Float.isFinite(crop.getHeight())
                    || !Float.isFinite(crop.getX()) || !Float.isFinite(crop.getY())
                    || crop.getWidth() <= 0 || crop.getHeight() <= 0) {
                log.warn("pdf_parse result=FAILED reason=INVALID_PAGE_GEOMETRY page={}", page);
                throw invalid();
            }
        }
    }

    private void checkTime(long deadline) {
        if (System.nanoTime() - deadline > 0) {
            long elapsed = System.nanoTime() - (deadline - parseTimeNanos);
            log.warn("pdf_parse result=FAILED reason=TIMEOUT elapsedMs={} budgetMs={}", elapsedMs(elapsed),
                    parseTimeNanos / 1_000_000L);
            throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "PROCESSING_TIMEOUT",
                    "PDF processing exceeded its time limit.");
        }
    }

    private static ApiProblem encryptedFailure() {
        log.warn("pdf_parse result=FAILED reason=ENCRYPTED");
        return encrypted();
    }

    private static ApiProblem invalidXref() {
        log.warn("pdf_parse result=FAILED reason=XREF_REBUILT");
        return invalid();
    }

    private static long elapsedMs(long elapsedNanos) {
        return elapsedNanos / 1_000_000L;
    }

    private static ApiProblem encrypted() {
        return new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "PDF_ENCRYPTED", "Encrypted PDFs are not supported.");
    }

    public static ApiProblem invalid() {
        return new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "PDF_INVALID", "The PDF is damaged or unsupported.");
    }
}
