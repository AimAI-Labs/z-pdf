package io.github.aimailabs.zpdf.pdf;

import static io.github.aimailabs.zpdf.pdf.PdfStreamCommandFormatter.formatContentBytes;
import static io.github.aimailabs.zpdf.pdf.PdfStreamPageCollector.finiteOrZero;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.PdfPage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Extracts page graphics, annotations and decoded content streams. */
@Component
public class PdfContentStreamExtractor {
    static final int DEFAULT_MAX_TOTAL_EVENTS = 20_000;
    static final int DEFAULT_MAX_PAGE_RAW_BYTES = 64 * 1024;
    static final int DEFAULT_MAX_TOTAL_RAW_BYTES = 512 * 1024;
    static final int DEFAULT_MAX_TOTAL_SEGMENTS = 100_000;

    private final PdfInspection inspection;
    private final int maxTotalEvents;
    private final int maxPageRawBytes;
    private final int maxTotalRawBytes;
    private final int maxTotalSegments;

    @Autowired
    public PdfContentStreamExtractor(PdfInspection inspection) {
        this(inspection, DEFAULT_MAX_TOTAL_EVENTS, DEFAULT_MAX_PAGE_RAW_BYTES, DEFAULT_MAX_TOTAL_RAW_BYTES,
                DEFAULT_MAX_TOTAL_SEGMENTS);
    }

    PdfContentStreamExtractor(PdfInspection inspection, int maxTotalEvents, int maxPageRawBytes, int maxTotalRawBytes,
            int maxTotalSegments) {
        if (maxTotalEvents < 1 || maxPageRawBytes < 1 || maxTotalRawBytes < 1 || maxTotalSegments < 1) {
            throw new IllegalArgumentException("Stream extraction limits must be positive");
        }
        this.inspection = inspection;
        this.maxTotalEvents = maxTotalEvents;
        this.maxPageRawBytes = maxPageRawBytes;
        this.maxTotalRawBytes = maxTotalRawBytes;
        this.maxTotalSegments = maxTotalSegments;
    }

    public Extraction extract(Path path) {
        return inspection.read(path, (document, checkDeadline) -> {
            int pageCount = document.getNumberOfPages();
            List<PageStream> pages = new ArrayList<>(pageCount);
            int totalEvents = 0;
            boolean eventsTruncated = false;
            int remainingRawBytes = maxTotalRawBytes;
            int remainingSegments = maxTotalSegments;

            for (int pageNumber = 1; pageNumber <= pageCount; pageNumber++) {
                checkDeadline.run();
                PdfPage page = document.getPage(pageNumber);
                Rectangle cropBox = page.getCropBox();

                List<StreamEvent> pageEvents = new ArrayList<>();
                if (totalEvents < maxTotalEvents || !eventsTruncated) {
                    var collector = new PdfStreamPageCollector(
                            maxTotalEvents - totalEvents, remainingSegments, checkDeadline);
                    new PdfStreamPageProcessor(collector).processPageContent(page);
                    collector.collectAnnotations(page);
                    pageEvents = collector.events();
                    totalEvents += pageEvents.size();
                    remainingSegments -= collector.segmentCount();
                    if (collector.truncated()) {
                        eventsTruncated = true;
                    }
                }

                RawStreamSlice rawSlice = readRawStream(page, remainingRawBytes);
                remainingRawBytes -= rawSlice.consumedBytes();

                pages.add(new PageStream(
                        pageNumber,
                        finiteOrZero(cropBox.getWidth()),
                        finiteOrZero(cropBox.getHeight()),
                        List.copyOf(pageEvents),
                        rawSlice.content(),
                        rawSlice.originalByteLength(),
                        rawSlice.truncated()));
            }

            return new Extraction(pageCount, totalEvents, eventsTruncated, List.copyOf(pages));
        });
    }

    private RawStreamSlice readRawStream(PdfPage page, int remainingRawBytes) {
        if (page.getContentStreamCount() == 0) {
            return new RawStreamSlice("", 0, false, 0);
        }
        if (remainingRawBytes <= 0) {
            return new RawStreamSlice("", null, true, 0);
        }
        byte[] raw = page.getContentBytes();
        if (raw == null || raw.length == 0) {
            return new RawStreamSlice("", 0, false, 0);
        }
        int limit = Math.min(raw.length, Math.min(maxPageRawBytes, remainingRawBytes));
        String content = formatContentBytes(raw, limit);
        return new RawStreamSlice(content, raw.length, limit < raw.length, limit);
    }

    private record RawStreamSlice(String content, Integer originalByteLength, boolean truncated, int consumedBytes) {
    }

    public record Baseline(float x, float y, float width, float height) {
    }

    public sealed interface StreamEvent permits TextEvent, ImageEvent, LineEvent, ObjectEvent {
        int index();

        String type();

        Baseline baseline();

        List<Float> rect();

        String rawContent();

        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        List<String> rawOmissions();
    }

    public record TextEvent(int index, String type, String text, Baseline baseline, List<Float> rect,
            String fontName, Float fontSize, String rawContent,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> rawOmissions) implements StreamEvent {
        public TextEvent {
            rawOmissions = rawOmissions == null || rawOmissions.isEmpty() ? List.of() : List.copyOf(rawOmissions);
        }

        public TextEvent(int index, String type, String text, Baseline baseline, List<Float> rect,
                String fontName, Float fontSize, String rawContent) {
            this(index, type, text, baseline, rect, fontName, fontSize, rawContent, List.of());
        }
    }

    public record ImageEvent(int index, String type, String resourceName, boolean inline, Baseline baseline,
            List<Float> rect, Integer pixelWidth, Integer pixelHeight, String rawContent,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> rawOmissions) implements StreamEvent {
        public ImageEvent {
            rawOmissions = rawOmissions == null || rawOmissions.isEmpty() ? List.of() : List.copyOf(rawOmissions);
        }

        public ImageEvent(int index, String type, String resourceName, boolean inline, Baseline baseline,
                List<Float> rect, Integer pixelWidth, Integer pixelHeight, String rawContent) {
            this(index, type, resourceName, inline, baseline, rect, pixelWidth, pixelHeight, rawContent, List.of());
        }
    }

    public record LineEvent(int index, String type, Baseline baseline, List<Float> rect,
            List<List<Float>> segments, boolean closed, boolean stroke, boolean fill, Float lineWidth,
            boolean segmentsTruncated, String shape, boolean clip, boolean pattern, Integer fillRule,
            Integer clipRule, String rawContent,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> rawOmissions) implements StreamEvent {
        public LineEvent {
            rawOmissions = rawOmissions == null || rawOmissions.isEmpty() ? List.of() : List.copyOf(rawOmissions);
        }

        public LineEvent(int index, String type, Baseline baseline, List<Float> rect,
                List<List<Float>> segments, boolean closed, boolean stroke, boolean fill, Float lineWidth,
                boolean segmentsTruncated, String shape, boolean clip, boolean pattern, Integer fillRule,
                Integer clipRule, String rawContent) {
            this(index, type, baseline, rect, segments, closed, stroke, fill, lineWidth, segmentsTruncated, shape,
                    clip, pattern, fillRule, clipRule, rawContent, List.of());
        }
    }

    public record SignatureStreamInfo(
            boolean signed,
            String widgetObjRef,
            String signatureObjRef,
            String filter,
            String subFilter,
            String signerName,
            String signingTime,
            String reason,
            String location,
            String contactInfo,
            List<Long> byteRange,
            Integer contentsBytes,
            Integer contentsSlotBytes,
            String appearanceObjRef,
            List<Float> appearanceBBox,
            Integer appearanceStreamBytes,
            boolean hasSealImage,
            Integer sealImageWidth,
            Integer sealImageHeight,
            List<String> flags) {
        public SignatureStreamInfo {
            byteRange = byteRange == null ? List.of() : List.copyOf(byteRange);
            appearanceBBox = appearanceBBox == null ? List.of() : List.copyOf(appearanceBBox);
            flags = flags == null ? List.of() : List.copyOf(flags);
        }
    }

    public record ObjectEvent(int index, String type, Baseline baseline, List<Float> rect,
            String subtype, String name, String value, String rawContent,
            SignatureStreamInfo signatureInfo,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> rawOmissions) implements StreamEvent {
        public ObjectEvent {
            rawOmissions = rawOmissions == null || rawOmissions.isEmpty() ? List.of() : List.copyOf(rawOmissions);
        }

        public ObjectEvent(int index, String type, Baseline baseline, List<Float> rect,
                String subtype, String name, String value, String rawContent,
                SignatureStreamInfo signatureInfo) {
            this(index, type, baseline, rect, subtype, name, value, rawContent, signatureInfo, List.of());
        }

        public ObjectEvent(int index, String type, Baseline baseline, List<Float> rect,
                String subtype, String name, String value, String rawContent) {
            this(index, type, baseline, rect, subtype, name, value, rawContent, null, List.of());
        }
    }

    public record PageStream(int pageNumber, float width, float height, List<StreamEvent> events,
            String contentStream, Integer contentStreamByteLength, boolean contentStreamTruncated) {
    }

    public record Extraction(int pageCount, int totalEvents, boolean eventsTruncated, List<PageStream> pages) {
    }
}
