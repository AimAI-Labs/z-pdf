package io.github.aimailabs.zpdf.pdf;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import com.itextpdf.kernel.font.PdfFont;
import com.itextpdf.kernel.geom.IShape;
import com.itextpdf.kernel.geom.Line;
import com.itextpdf.kernel.geom.LineSegment;
import com.itextpdf.kernel.geom.Matrix;
import com.itextpdf.kernel.geom.Point;
import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.geom.Subpath;
import com.itextpdf.kernel.geom.Vector;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfNumber;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.canvas.parser.EventType;
import com.itextpdf.kernel.pdf.canvas.parser.PdfCanvasProcessor;
import com.itextpdf.kernel.pdf.canvas.parser.data.IEventData;
import com.itextpdf.kernel.pdf.canvas.parser.data.ImageRenderInfo;
import com.itextpdf.kernel.pdf.canvas.parser.data.PathRenderInfo;
import com.itextpdf.kernel.pdf.canvas.parser.data.TextRenderInfo;
import com.itextpdf.kernel.pdf.canvas.parser.listener.IEventListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 基于 iText 9.8.1 提取 PDF 全页渲染事件流（RENDER_TEXT / RENDER_IMAGE）与页面原始 Content Stream。
 */
@Component
public class PdfContentStreamExtractor {
    static final int DEFAULT_MAX_TOTAL_EVENTS = 20_000;
    static final int DEFAULT_MAX_PAGE_RAW_BYTES = 64 * 1024;
    static final int DEFAULT_MAX_TOTAL_RAW_BYTES = 512 * 1024;
    static final int DEFAULT_MAX_TOTAL_SEGMENTS = 100_000;
    private static final int MAX_SEGMENTS_PER_PATH = 256;
    private static final float MIN_FILLED_LINE_THICKNESS = 2.5f;
    private static final float MIN_SEGMENT_LENGTH = 0.01f;

    private static final Set<EventType> SUPPORTED_EVENTS = EnumSet.of(
            EventType.RENDER_TEXT,
            EventType.RENDER_IMAGE,
            EventType.RENDER_PATH);
    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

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

    PdfContentStreamExtractor(PdfInspection inspection, int maxTotalEvents, int maxPageRawBytes, int maxTotalRawBytes) {
        this(inspection, maxTotalEvents, maxPageRawBytes, maxTotalRawBytes, DEFAULT_MAX_TOTAL_SEGMENTS);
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
                if (!eventsTruncated) {
                    var collector = new PageEventCollector(
                            maxTotalEvents - totalEvents, remainingSegments, checkDeadline);
                    new PdfCanvasProcessor(collector).processPageContent(page);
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

    static String formatContentBytes(byte[] raw, int length) {
        int count = Math.min(raw.length, Math.max(0, length));
        StringBuilder out = new StringBuilder(count);
        for (int i = 0; i < count; i++) {
            int value = raw[i] & 0xFF;
            if (value == '\r' || value == '\n' || value == '\t' || (value >= 0x20 && value <= 0x7E)) {
                out.append((char) value);
            } else {
                out.append("\\x")
                        .append(HEX[(value >>> 4) & 0x0F])
                        .append(HEX[value & 0x0F]);
            }
        }
        return out.toString();
    }

    private static Baseline toBaseline(Rectangle rect) {
        if (rect == null) {
            return new Baseline(0f, 0f, 0f, 0f);
        }
        return new Baseline(
                finiteOrZero(rect.getX()),
                finiteOrZero(rect.getY()),
                finiteOrZero(rect.getWidth()),
                finiteOrZero(rect.getHeight()));
    }

    private static List<Float> toTextRect(TextRenderInfo info, Baseline baseline) {
        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;

        for (LineSegment segment : new LineSegment[] {
                info.getAscentLine(),
                info.getDescentLine(),
                info.getBaseline()
        }) {
            if (segment == null) {
                continue;
            }
            Rectangle box = segment.getBoundingRectangle();
            if (box == null) {
                continue;
            }
            float x1 = box.getX();
            float y1 = box.getY();
            float x2 = x1 + box.getWidth();
            float y2 = y1 + box.getHeight();
            if (Float.isFinite(x1) && Float.isFinite(y1) && Float.isFinite(x2) && Float.isFinite(y2)) {
                minX = Math.min(minX, Math.min(x1, x2));
                minY = Math.min(minY, Math.min(y1, y2));
                maxX = Math.max(maxX, Math.max(x1, x2));
                maxY = Math.max(maxY, Math.max(y1, y2));
            }
        }

        if (!Float.isFinite(minX) || !Float.isFinite(minY) || !Float.isFinite(maxX) || !Float.isFinite(maxY)
                || (maxX <= minX && maxY <= minY)) {
            float x1 = baseline.x();
            float y1 = baseline.y();
            float x2 = x1 + baseline.width();
            float y2 = y1 + baseline.height();
            return List.of(
                    finiteOrZero(Math.min(x1, x2)),
                    finiteOrZero(Math.min(y1, y2)),
                    finiteOrZero(Math.max(x1, x2)),
                    finiteOrZero(Math.max(y1, y2)));
        }

        return List.of(finiteOrZero(minX), finiteOrZero(minY), finiteOrZero(maxX), finiteOrZero(maxY));
    }

    private static List<Float> toImageRect(Matrix ctm) {
        if (ctm == null) {
            return List.of(0f, 0f, 0f, 0f);
        }
        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;

        float[][] corners = { { 0f, 0f }, { 1f, 0f }, { 0f, 1f }, { 1f, 1f } };
        for (float[] corner : corners) {
            Vector transformed = new Vector(corner[0], corner[1], 1f).cross(ctm);
            float x = transformed.get(Vector.I1);
            float y = transformed.get(Vector.I2);
            if (!Float.isFinite(x) || !Float.isFinite(y)) {
                return List.of(0f, 0f, 0f, 0f);
            }
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
        }
        return List.of(finiteOrZero(minX), finiteOrZero(minY), finiteOrZero(maxX), finiteOrZero(maxY));
    }

    private static String safeFontName(TextRenderInfo info) {
        try {
            PdfFont font = info.getFont();
            if (font == null || font.getFontProgram() == null || font.getFontProgram().getFontNames() == null) {
                return null;
            }
            String name = font.getFontProgram().getFontNames().getFontName();
            return (name == null || name.isBlank()) ? null : name;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static Float safeFontSize(TextRenderInfo info) {
        try {
            float size = info.getFontSize();
            return Float.isFinite(size) ? size : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static Integer[] safeImagePixels(ImageRenderInfo info) {
        try {
            var image = info.getImage();
            if (image == null || image.getPdfObject() == null) {
                return new Integer[] { null, null };
            }
            var dict = image.getPdfObject();
            PdfNumber width = dict.getAsNumber(PdfName.Width);
            PdfNumber height = dict.getAsNumber(PdfName.Height);
            return new Integer[] {
                    width == null ? null : width.intValue(),
                    height == null ? null : height.intValue()
            };
        } catch (RuntimeException ignored) {
            return new Integer[] { null, null };
        }
    }

    private static float finiteOrZero(float value) {
        return Float.isFinite(value) ? value : 0f;
    }

    private static final class PageEventCollector implements IEventListener {
        private final int remainingLimit;
        private final int segmentBudget;
        private final Runnable checkDeadline;
        private final List<StreamEvent> events = new ArrayList<>();
        private boolean truncated;
        private int seenCount;
        private int segmentsUsed;

        private PageEventCollector(int remainingLimit, int segmentBudget, Runnable checkDeadline) {
            this.remainingLimit = remainingLimit;
            this.segmentBudget = segmentBudget;
            this.checkDeadline = checkDeadline;
        }

        @Override
        public void eventOccurred(IEventData data, EventType type) {
            if ((++seenCount & 0xFF) == 0) {
                checkDeadline.run();
            }
            if (events.size() >= remainingLimit) {
                truncated = true;
                return;
            }
            if (type == EventType.RENDER_TEXT && data instanceof TextRenderInfo textInfo) {
                String text = textInfo.getText();
                if (text == null) {
                    text = "";
                }
                Baseline baseline = toBaseline(
                        textInfo.getBaseline() == null ? null : textInfo.getBaseline().getBoundingRectangle());
                List<Float> rect = toTextRect(textInfo, baseline);
                events.add(new TextEvent(
                        events.size(),
                        "TEXT",
                        text,
                        baseline,
                        rect,
                        safeFontName(textInfo),
                        safeFontSize(textInfo)));
            } else if (type == EventType.RENDER_IMAGE && data instanceof ImageRenderInfo imageInfo) {
                PdfName resourceName = imageInfo.getImageResourceName();
                Integer[] pixels = safeImagePixels(imageInfo);
                events.add(new ImageEvent(
                        events.size(),
                        "IMAGE",
                        resourceName == null ? null : resourceName.getValue(),
                        imageInfo.isInline(),
                        null,
                        toImageRect(imageInfo.getImageCtm()),
                        pixels[0],
                        pixels[1]));
            } else if (type == EventType.RENDER_PATH && data instanceof PathRenderInfo pathInfo
                    && pathInfo.getOperation() != PathRenderInfo.NO_OP) {
                LineEvent lineEvent = toLineEvent(events.size(), pathInfo);
                if (lineEvent != null) {
                    events.add(lineEvent);
                }
            }
        }

        private LineEvent toLineEvent(int index, PathRenderInfo info) {
            if (info.getPath() == null || info.getPath().isEmpty()) {
                return null;
            }
            com.itextpdf.kernel.geom.Path path = new com.itextpdf.kernel.geom.Path(info.getPath());
            boolean closed = false;
            for (Subpath subpath : path.getSubpaths()) {
                if (subpath.isClosed()) {
                    closed = true;
                    break;
                }
            }
            path.replaceCloseWithLine();

            Matrix ctm = info.getCtm();
            List<List<Float>> segments = new ArrayList<>();
            float minX = Float.POSITIVE_INFINITY;
            float minY = Float.POSITIVE_INFINITY;
            float maxX = Float.NEGATIVE_INFINITY;
            float maxY = Float.NEGATIVE_INFINITY;
            boolean segmentsTruncated = false;

            search:
            for (Subpath subpath : path.getSubpaths()) {
                for (IShape shape : subpath.getSegments()) {
                    if (!(shape instanceof Line line)) {
                        continue;
                    }
                    List<Point> points = line.getBasePoints();
                    if (points.size() < 2) {
                        continue;
                    }
                    Vector start = transformPoint(points.get(0), ctm);
                    Vector end = transformPoint(points.get(1), ctm);
                    float x1 = start.get(Vector.I1);
                    float y1 = start.get(Vector.I2);
                    float x2 = end.get(Vector.I1);
                    float y2 = end.get(Vector.I2);
                    if (!Float.isFinite(x1) || !Float.isFinite(y1) || !Float.isFinite(x2)
                            || !Float.isFinite(y2)) {
                        continue;
                    }
                    if (Math.abs(x2 - x1) < MIN_SEGMENT_LENGTH && Math.abs(y2 - y1) < MIN_SEGMENT_LENGTH) {
                        continue;
                    }
                    if (segments.size() >= MAX_SEGMENTS_PER_PATH
                            || segmentsUsed + segments.size() >= segmentBudget) {
                        segmentsTruncated = true;
                        if (segmentsUsed + segments.size() >= segmentBudget) {
                            truncated = true;
                        }
                        break search;
                    }
                    segments.add(List.of(finiteOrZero(x1), finiteOrZero(y1), finiteOrZero(x2), finiteOrZero(y2)));
                    minX = Math.min(minX, Math.min(x1, x2));
                    minY = Math.min(minY, Math.min(y1, y2));
                    maxX = Math.max(maxX, Math.max(x1, x2));
                    maxY = Math.max(maxY, Math.max(y1, y2));
                }
            }

            if (segments.isEmpty()) {
                return null;
            }

            boolean stroke = (info.getOperation() & PathRenderInfo.STROKE) != 0;
            boolean fill = (info.getOperation() & PathRenderInfo.FILL) != 0;
            Float lineWidth = safeLineWidth(info);
            float thickness = Math.min(maxX - minX, maxY - minY);
            float thinLimit = Math.max(MIN_FILLED_LINE_THICKNESS, lineWidth == null ? 0f : lineWidth);
            if (!stroke && fill && thickness > thinLimit) {
                return null;
            }

            segmentsUsed += segments.size();
            return new LineEvent(
                    index,
                    "LINE",
                    null,
                    List.of(finiteOrZero(minX), finiteOrZero(minY), finiteOrZero(maxX), finiteOrZero(maxY)),
                    List.copyOf(segments),
                    closed,
                    stroke,
                    fill,
                    lineWidth,
                    segmentsTruncated);
        }

        private static Vector transformPoint(Point point, Matrix ctm) {
            Vector vector = new Vector((float) point.getX(), (float) point.getY(), 1f);
            return ctm == null ? vector : vector.cross(ctm);
        }

        private static Float safeLineWidth(PathRenderInfo info) {
            try {
                float width = info.getLineWidth();
                return Float.isFinite(width) ? width : null;
            } catch (RuntimeException ignored) {
                return null;
            }
        }

        @Override
        public Set<EventType> getSupportedEvents() {
            return SUPPORTED_EVENTS;
        }

        List<StreamEvent> events() {
            return events;
        }

        boolean truncated() {
            return truncated;
        }

        int segmentCount() {
            return segmentsUsed;
        }
    }

    private record RawStreamSlice(String content, Integer originalByteLength, boolean truncated, int consumedBytes) {
    }

    public record Baseline(float x, float y, float width, float height) {
    }

    public sealed interface StreamEvent permits TextEvent, ImageEvent, LineEvent {
        int index();

        String type();

        Baseline baseline();

        List<Float> rect();
    }

    public record TextEvent(int index, String type, String text, Baseline baseline, List<Float> rect,
            String fontName, Float fontSize) implements StreamEvent {
    }

    public record ImageEvent(int index, String type, String resourceName, boolean inline, Baseline baseline,
            List<Float> rect, Integer pixelWidth, Integer pixelHeight) implements StreamEvent {
    }

    public record LineEvent(int index, String type, Baseline baseline, List<Float> rect,
            List<List<Float>> segments, boolean closed, boolean stroke, boolean fill, Float lineWidth,
            boolean segmentsTruncated) implements StreamEvent {
    }

    public record PageStream(int pageNumber, float width, float height, List<StreamEvent> events,
            String contentStream, Integer contentStreamByteLength, boolean contentStreamTruncated) {
    }

    public record Extraction(int pageCount, int totalEvents, boolean eventsTruncated, List<PageStream> pages) {
    }
}
