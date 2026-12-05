package io.github.aimailabs.zpdf.pdf;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import com.itextpdf.kernel.colors.PatternColor;
import com.itextpdf.kernel.font.PdfFont;
import com.itextpdf.kernel.geom.IShape;
import com.itextpdf.kernel.geom.Line;
import com.itextpdf.kernel.geom.LineSegment;
import com.itextpdf.kernel.geom.Matrix;
import com.itextpdf.kernel.geom.Point;
import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.geom.Subpath;
import com.itextpdf.kernel.geom.Vector;
import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDictionary;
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

/** Extracts page graphics, annotations and decoded content streams. */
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
                if (totalEvents < maxTotalEvents || !eventsTruncated) {
                    var collector = new PageEventCollector(
                            maxTotalEvents - totalEvents, remainingSegments, checkDeadline);
                    new PageProcessor(collector).processPageContent(page);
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

    private static List<Float> objectRect(PdfArray coordinates, Matrix transform) {
        if (coordinates == null || coordinates.size() != 4) {
            return null;
        }
        float[] values = new float[4];
        for (int i = 0; i < values.length; i++) {
            PdfNumber number = coordinates.getAsNumber(i);
            if (number == null || !Float.isFinite(number.floatValue())) {
                return null;
            }
            values[i] = number.floatValue();
        }
        return toImageRect(new Matrix(values[2] - values[0], 0, 0, values[3] - values[1], values[0], values[1])
                .multiply(transform));
    }

    private static String nameValue(PdfName name) {
        return name == null ? null : name.getValue();
    }

    private static final class PageProcessor extends PdfCanvasProcessor {
        private PageProcessor(PageEventCollector collector) {
            super(collector);
            var operators = new PdfName[] { PdfName.XObject, PdfName.Shading };
            for (PdfName category : operators) {
                String operator = PdfName.XObject.equals(category) ? "Do" : "sh";
                var original = registerContentOperator(operator, (processor, literal, operands) -> {});
                registerContentOperator(operator, (processor, literal, operands) -> {
                    if (!operands.isEmpty() && operands.getFirst() instanceof PdfName name
                            && getResources().getResourceObject(category, name) instanceof PdfDictionary resource) {
                        Matrix ctm = getGraphicsState().getCtm();
                        if (PdfName.Shading.equals(category)) {
                            Integer shadingType = resource.getAsInt(PdfName.ShadingType);
                            collector.addObject("SHADING", shadingType == null ? null : shadingType.toString(),
                                    name.getValue(), objectRect(resource.getAsArray(PdfName.BBox), ctm));
                        } else if (!PdfName.Image.equals(resource.getAsName(PdfName.Subtype))) {
                            var matrix = resource.getAsArray(PdfName.Matrix);
                            if (matrix != null && matrix.size() == 6) {
                                float[] m = matrix.toFloatArray();
                                ctm = new Matrix(m[0], m[1], m[2], m[3], m[4], m[5]).multiply(ctm);
                            }
                            collector.addObject("XOBJECT", nameValue(resource.getAsName(PdfName.Subtype)),
                                    name.getValue(), objectRect(resource.getAsArray(PdfName.BBox), ctm));
                        }
                    }
                    if (original != null) {
                        original.invoke(processor, literal, operands);
                    }
                });
            }
        }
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
            if (!canAddEvent()) {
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
                    && (pathInfo.getOperation() != PathRenderInfo.NO_OP || pathInfo.isPathModifiesClippingPath())) {
                LineEvent pathEvent = toPathEvent(events.size(), pathInfo);
                if (pathEvent != null) {
                    events.add(pathEvent);
                }
            }
        }

        private boolean canAddEvent() {
            if ((++seenCount & 0xFF) == 0) {
                checkDeadline.run();
            }
            if (events.size() < remainingLimit) {
                return true;
            }
            truncated = true;
            return false;
        }

        private void addObject(String type, String subtype, String name, List<Float> rect) {
            if (canAddEvent()) {
                events.add(new ObjectEvent(events.size(), type, null, rect, subtype, name));
            }
        }

        private void collectAnnotations(PdfPage page) {
            PdfArray annotations = page.getPdfObject().getAsArray(PdfName.Annots);
            if (annotations == null) {
                return;
            }
            for (int i = 0; i < annotations.size(); i++) {
                if (!canAddEvent()) {
                    return;
                }
                PdfDictionary annotation = annotations.getAsDictionary(i);
                if (annotation == null) {
                    continue;
                }
                PdfName subtype = annotation.getAsName(PdfName.Subtype);
                var rect = objectRect(annotation.getAsArray(PdfName.Rect), new Matrix());
                if (PdfName.Widget.equals(subtype)) {
                    events.add(widgetEvent(annotation, rect));
                } else {
                    events.add(new ObjectEvent(events.size(), "ANNOTATION", null, rect, nameValue(subtype), null));
                }
            }
        }

        private ObjectEvent widgetEvent(PdfDictionary widget, List<Float> rect) {
            List<String> names = new ArrayList<>();
            var visited = new IdentityHashMap<PdfDictionary, Boolean>();
            PdfName fieldType = null;
            Integer flags = null;
            for (PdfDictionary field = widget; field != null && visited.size() < 64
                    && visited.put(field, Boolean.TRUE) == null; field = field.getAsDictionary(PdfName.Parent)) {
                var title = field.getAsString(PdfName.T);
                if (title != null) {
                    String part = title.toUnicodeString();
                    names.add(part.substring(0, Math.min(128, part.length())));
                }
                if (fieldType == null) {
                    fieldType = field.getAsName(PdfName.FT);
                }
                if (flags == null) {
                    flags = field.getAsInt(PdfName.Ff);
                }
            }
            int mask = flags == null ? 0 : flags;
            String kind = switch (fieldType == null ? "" : fieldType.getValue()) {
                case "Tx" -> (mask & (1 << 20)) != 0 ? "FileSelect"
                        : (mask & (1 << 13)) != 0 ? "Password"
                        : (mask & (1 << 12)) != 0 ? "MultilineText" : "Text";
                case "Btn" -> (mask & (1 << 16)) != 0 ? "PushButton"
                        : (mask & (1 << 15)) != 0 ? "RadioButton" : "CheckBox";
                case "Ch" -> (mask & (1 << 17)) != 0 ? "ComboBox" : "ListBox";
                case "Sig" -> "Signature";
                default -> nameValue(fieldType);
            };
            String name = names.isEmpty() ? null : String.join(".", names.reversed());
            return new ObjectEvent(events.size(), "WIDGET", null, rect, kind,
                    name == null ? null : name.substring(0, Math.min(512, name.length())));
        }

        private LineEvent toPathEvent(int index, PathRenderInfo info) {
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
            boolean curved = false;
            int segmentsSeen = 0;
            int segmentCount = 0;
            int subpathsWithGeometry = 0;
            int previousAxis = 0;
            boolean rectangular = closed;

            for (Subpath subpath : path.getSubpaths()) {
                int startSegmentCount = segmentCount;
                for (IShape shape : subpath.getSegments()) {
                    if ((++segmentsSeen & 0xFF) == 0) {
                        checkDeadline.run();
                    }
                    List<Point> points = shape.getBasePoints();
                    List<Float> coordinates = new ArrayList<>(points.size() * 2);
                    for (Point point : points) {
                        Vector transformed = transformPoint(point, ctm);
                        float x = transformed.get(Vector.I1);
                        float y = transformed.get(Vector.I2);
                        if (!Float.isFinite(x) || !Float.isFinite(y)) {
                            break;
                        }
                        coordinates.add(x);
                        coordinates.add(y);
                    }
                    if (points.size() < 2 || coordinates.size() != points.size() * 2) {
                        continue;
                    }
                    boolean straight = shape instanceof Line;
                    if (straight && Math.abs(coordinates.get(2) - coordinates.get(0)) < MIN_SEGMENT_LENGTH
                            && Math.abs(coordinates.get(3) - coordinates.get(1)) < MIN_SEGMENT_LENGTH) {
                        continue;
                    }
                    segmentCount++;
                    curved |= !straight;
                    if (rectangular) {
                        Point start = points.getFirst();
                        Point end = points.getLast();
                        int axis = start.getX() == end.getX() ? 1 : start.getY() == end.getY() ? 2 : 0;
                        rectangular = straight && axis != 0 && axis != previousAxis;
                        previousAxis = axis;
                    }
                    for (int i = 0; i < coordinates.size(); i += 2) {
                        float x = coordinates.get(i);
                        float y = coordinates.get(i + 1);
                        minX = Math.min(minX, x);
                        minY = Math.min(minY, y);
                        maxX = Math.max(maxX, x);
                        maxY = Math.max(maxY, y);
                    }
                    if (segments.size() >= MAX_SEGMENTS_PER_PATH
                            || segmentsUsed + segments.size() >= segmentBudget) {
                        segmentsTruncated = true;
                        truncated |= segmentsUsed + segments.size() >= segmentBudget;
                        continue;
                    }
                    segments.add(List.copyOf(coordinates));
                }
                if (segmentCount > startSegmentCount) {
                    subpathsWithGeometry++;
                }
            }

            if (!Float.isFinite(minX)) {
                return null;
            }

            boolean stroke = (info.getOperation() & PathRenderInfo.STROKE) != 0;
            boolean fill = (info.getOperation() & PathRenderInfo.FILL) != 0;
            boolean clip = info.isPathModifiesClippingPath();
            boolean pattern = (fill && info.getFillColor() instanceof PatternColor)
                    || (stroke && info.getStrokeColor() instanceof PatternColor);
            Float lineWidth = safeLineWidth(info);
            float thickness = Math.min(maxX - minX, maxY - minY);
            float thinLimit = Math.max(MIN_FILLED_LINE_THICKNESS, lineWidth == null ? 0f : lineWidth);
            boolean line = !curved && !clip && !pattern && (stroke || thickness <= thinLimit);
            String shape = curved ? "CURVE" : rectangular && subpathsWithGeometry == 1 && segmentCount == 4 ? "RECTANGLE"
                    : closed ? "POLYGON" : segmentCount == 1 ? "LINE" : "POLYLINE";

            segmentsUsed += segments.size();
            return new LineEvent(
                    index,
                    line ? "LINE" : "PATH",
                    null,
                    List.of(minX, minY, maxX, maxY),
                    List.copyOf(segments),
                    closed,
                    stroke,
                    fill,
                    lineWidth,
                    segmentsTruncated,
                    shape,
                    clip,
                    pattern,
                    fill ? info.getRule() : null,
                    clip ? info.getClippingRule() : null);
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

    public sealed interface StreamEvent permits TextEvent, ImageEvent, LineEvent, ObjectEvent {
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
            boolean segmentsTruncated, String shape, boolean clip, boolean pattern, Integer fillRule,
            Integer clipRule) implements StreamEvent {
    }

    public record ObjectEvent(int index, String type, Baseline baseline, List<Float> rect,
            String subtype, String name) implements StreamEvent {
    }

    public record PageStream(int pageNumber, float width, float height, List<StreamEvent> events,
            String contentStream, Integer contentStreamByteLength, boolean contentStreamTruncated) {
    }

    public record Extraction(int pageCount, int totalEvents, boolean eventsTruncated, List<PageStream> pages) {
    }
}
