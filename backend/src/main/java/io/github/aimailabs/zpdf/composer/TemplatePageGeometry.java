package io.github.aimailabs.zpdf.composer;

import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.clamp;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.cleanLabel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import com.itextpdf.kernel.font.PdfFont;
import com.itextpdf.kernel.geom.IShape;
import com.itextpdf.kernel.geom.Line;
import com.itextpdf.kernel.geom.LineSegment;
import com.itextpdf.kernel.geom.Matrix;
import com.itextpdf.kernel.geom.Point;
import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.geom.Subpath;
import com.itextpdf.kernel.geom.Vector;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.canvas.parser.EventType;
import com.itextpdf.kernel.pdf.canvas.parser.PdfCanvasProcessor;
import com.itextpdf.kernel.pdf.canvas.parser.data.IEventData;
import com.itextpdf.kernel.pdf.canvas.parser.data.PathRenderInfo;
import com.itextpdf.kernel.pdf.canvas.parser.data.TextRenderInfo;
import com.itextpdf.kernel.pdf.canvas.parser.listener.IEventListener;

final class TemplatePageGeometry {
    record Geometry(List<TextSpan> spans, List<HLine> hLines, List<VLine> vLines, List<Box> checkSquares) {
    }

    static Geometry collect(PdfPage page) {
        return collect(page, page.getCropBox(), false);
    }

    static Geometry collectLayout(PdfPage page, Rectangle crop) {
        return collect(page, crop, true);
    }

    private static Geometry collect(PdfPage page, Rectangle crop, boolean layout) {
        var collector = new PageGeometryCollector(crop, layout);
        new PdfCanvasProcessor(collector).processPageContent(page);
        List<TextSpan> lines = mergeSpansIntoLines(collector.spans, layout);
        return new Geometry(layout ? VisualFieldDetector.splitLines(lines, collector.hLines) : lines,
                collector.hLines, collector.vLines, collector.checkSquares);
    }

    record HLine(float y, float x1, float x2) {
    }

    record VLine(float x, float y1, float y2) {
    }

    record Box(float x, float y, float width, float height) {
        float right() {
            return x + width;
        }

        float bottom() {
            return y + height;
        }
    }

    record TextSpan(String text, float x, float y, float width, float height, float fontSize, boolean bold,
            float[] positions) {
        TextSpan(String text, float x, float y, float width, float height, float fontSize, boolean bold) {
            this(text, x, y, width, height, fontSize, bold, null);
        }

        float right() {
            return x + width;
        }

        Box box() {
            return new Box(x, y, width, height);
        }

        float xAt(int index) {
            if (index == text.length()) {
                return right();
            }
            return positions == null ? x + width * index / text.length() : positions[index];
        }

        TextSpan slice(int start, int end) {
            return new TextSpan(text.substring(start, end), xAt(start), y, xAt(end) - xAt(start), height, fontSize, bold);
        }
    }

    private static final class PageGeometryCollector implements IEventListener {
        private static final Set<EventType> SUPPORTED = EnumSet.of(EventType.RENDER_TEXT, EventType.RENDER_PATH);
        private static final Pattern FIELD_MARK = Pattern.compile("[□☐☑☒○◯_＿（()）]|^[\\s\\p{Zs}]|[\\s\\p{Zs}]{2,}|[\\s\\p{Zs}]$");
        private final Rectangle cropBox;
        private final boolean layout;
        private final List<TextSpan> spans = new ArrayList<>();
        private final List<HLine> hLines = new ArrayList<>();
        private final List<VLine> vLines = new ArrayList<>();
        private final List<Box> checkSquares = new ArrayList<>();

        private PageGeometryCollector(Rectangle cropBox, boolean layout) {
            this.cropBox = cropBox;
            this.layout = layout;
        }

        @Override
        public Set<EventType> getSupportedEvents() {
            return SUPPORTED;
        }

        @Override
        public void eventOccurred(IEventData data, EventType type) {
            if (type == EventType.RENDER_TEXT && data instanceof TextRenderInfo textInfo) {
                collectText(textInfo);
            } else if (type == EventType.RENDER_PATH && data instanceof PathRenderInfo pathInfo) {
                collectPath(pathInfo);
            }
        }

        private void collectText(TextRenderInfo info) {
            String text = info.getText();
            if (text == null || text.isBlank()) {
                return;
            }
            LineSegment ascent = info.getAscentLine();
            LineSegment descent = info.getDescentLine();
            LineSegment baseline = info.getBaseline();
            if (baseline == null) {
                return;
            }
            Rectangle baseBox = baseline.getBoundingRectangle();
            Rectangle ascBox = ascent == null ? baseBox : ascent.getBoundingRectangle();
            Rectangle descBox = descent == null ? baseBox : descent.getBoundingRectangle();
            float minX = Math.min(baseBox.getX(), Math.min(ascBox.getX(), descBox.getX()));
            float maxX = Math.max(baseBox.getRight(), Math.max(ascBox.getRight(), descBox.getRight()));
            float minY = Math.min(baseBox.getY(), Math.min(ascBox.getY(), descBox.getY()));
            float maxY = Math.max(baseBox.getTop(), Math.max(ascBox.getTop(), descBox.getTop()));

            float x = minX - cropBox.getX();
            float y = cropBox.getTop() - maxY;
            float w = Math.max(2f, maxX - minX);
            float h = Math.max(6f, maxY - minY);
            float fontSize = safeFontSize(info);
            boolean bold = isBoldText(info);
            // 中英文、序号和方框的字宽不同，按字符数等分会把控件放到序号或相邻文字上。
            float[] positions = null;
            if (layout && text.length() > 1 && FIELD_MARK.matcher(text).find()) {
                var chars = info.getCharacterRenderInfos();
                if (chars.size() == text.length()) {
                    positions = new float[text.length()];
                    for (int i = 0; i < chars.size(); i++) {
                        float px = chars.get(i).getBaseline().getStartPoint().get(Vector.I1) - cropBox.getX();
                        float previous = i == 0 ? x : positions[i - 1];
                        if (!Float.isFinite(px) || px < previous - 0.1f || px > x + w + 0.1f) {
                            positions = null;
                            break;
                        }
                        positions[i] = px;
                    }
                }
            }
            spans.add(new TextSpan(text, x, y, w, h, fontSize, bold, positions));
        }

        private void collectPath(PathRenderInfo info) {
            int op = info.getOperation();
            if (op == PathRenderInfo.NO_OP || info.getPath() == null || info.getPath().isEmpty()) {
                return;
            }
            boolean stroked = (op & PathRenderInfo.STROKE) != 0;
            boolean filled = (op & PathRenderInfo.FILL) != 0;
            if (!stroked && !filled) {
                return;
            }

            com.itextpdf.kernel.geom.Path copy = new com.itextpdf.kernel.geom.Path(info.getPath());
            copy.replaceCloseWithLine();
            Matrix ctm = info.getCtm();

            for (Subpath subpath : copy.getSubpaths()) {
                List<Point> vertices = new ArrayList<>();
                boolean straightOnly = true;
                for (IShape seg : subpath.getSegments()) {
                    if (!(seg instanceof Line)) {
                        straightOnly = false;
                    }
                    for (Point pt : seg.getBasePoints()) {
                        Vector v = new Vector((float) pt.getX(), (float) pt.getY(), 1f).cross(ctm);
                        float px = v.get(Vector.I1) - cropBox.getX();
                        float py = cropBox.getTop() - v.get(Vector.I2);
                        if (Float.isFinite(px) && Float.isFinite(py)) {
                            vertices.add(new Point(px, py));
                        }
                    }
                }
                if (vertices.size() < 2) {
                    continue;
                }

                // 计算子路径包围盒，识别极细填充矩形（作为表格线）以及小方框（作为复选框）
                float minX = Float.POSITIVE_INFINITY;
                float minY = Float.POSITIVE_INFINITY;
                float maxX = Float.NEGATIVE_INFINITY;
                float maxY = Float.NEGATIVE_INFINITY;
                for (Point pt : vertices) {
                    minX = Math.min(minX, (float) pt.getX());
                    minY = Math.min(minY, (float) pt.getY());
                    maxX = Math.max(maxX, (float) pt.getX());
                    maxY = Math.max(maxY, (float) pt.getY());
                }
                float w = maxX - minX;
                float h = maxY - minY;
                if (straightOnly && filled && w >= 16f && h > 0f && h <= 3.0f) {
                    hLines.add(new HLine((minY + maxY) / 2f, minX, maxX));
                } else if (straightOnly && filled && h >= 10f && w > 0f && w <= 3.0f) {
                    vLines.add(new VLine((minX + maxX) / 2f, minY, maxY));
                } else if (straightOnly && stroked && vertices.size() == 8
                        && vertices.getFirst().distance(vertices.getLast()) <= 0.5
                        && w >= 7f && w <= 17f && h >= 7f && h <= 17f
                        && Math.abs(w - h) <= 4f) {
                    // replaceCloseWithLine 已经把闭合标记转换为实体边，方框边缘不能再算作表格线。
                    checkSquares.add(new Box(minX, minY, w, h));
                    continue;
                }

                // 提取单条水平/垂直线段
                for (int i = 0; i < subpath.getSegments().size(); i++) {
                    IShape seg = subpath.getSegments().get(i);
                    if (!(seg instanceof Line)) {
                        continue;
                    }
                    List<Point> pts = seg.getBasePoints();
                    if (pts.size() != 2) {
                        continue;
                    }
                    Vector v1 = new Vector((float) pts.get(0).getX(), (float) pts.get(0).getY(), 1f).cross(ctm);
                    Vector v2 = new Vector((float) pts.get(1).getX(), (float) pts.get(1).getY(), 1f).cross(ctm);
                    float x1 = v1.get(Vector.I1) - cropBox.getX();
                    float y1 = cropBox.getTop() - v1.get(Vector.I2);
                    float x2 = v2.get(Vector.I1) - cropBox.getX();
                    float y2 = cropBox.getTop() - v2.get(Vector.I2);
                    if (stroked) {
                        if (Math.abs(y2 - y1) <= 1.2f && Math.abs(x2 - x1) >= 16f) {
                            hLines.add(new HLine((y1 + y2) / 2f, Math.min(x1, x2), Math.max(x1, x2)));
                        } else if (Math.abs(x2 - x1) <= 1.2f && Math.abs(y2 - y1) >= 10f) {
                            vLines.add(new VLine((x1 + x2) / 2f, Math.min(y1, y2), Math.max(y1, y2)));
                        }
                    }
                }
            }
        }
    }

    private static List<TextSpan> mergeSpansIntoLines(List<TextSpan> raw, boolean layout) {
        List<TextSpan> sorted = new ArrayList<>(raw);
        sorted.sort(Comparator.comparingDouble(TextSpan::y).thenComparingDouble(TextSpan::x));
        List<TextSpan> merged = new ArrayList<>();
        for (int i = 0; i < sorted.size();) {
            TextSpan first = sorted.get(i++);
            float right = first.right();
            float fontSize = first.fontSize();
            float height = first.height();
            boolean bold = first.bold();
            StringBuilder text = new StringBuilder(first.text());
            int start = i - 1;
            while (i < sorted.size()) {
                TextSpan next = sorted.get(i);
                float gap = next.x() - right;
                if (next.y() - first.y() > Math.max(4f, fontSize * 0.45f)
                        || gap < -2f || gap > Math.max(8f, fontSize * 0.85f)) {
                    break;
                }
                if (gap > fontSize * 0.25f && text.charAt(text.length() - 1) != ' ' && !next.text().startsWith(" ")) {
                    text.append(' ');
                }
                text.append(next.text());
                right = Math.max(right, next.right());
                height = Math.max(height, next.height());
                fontSize = Math.max(fontSize, next.fontSize());
                bold |= next.bold();
                i++;
            }
            if (i == start + 1) {
                merged.add(first);
                continue;
            }
            float[] positions = null;
            if (layout && PageGeometryCollector.FIELD_MARK.matcher(text).find()) {
                positions = new float[text.length()];
                int offset = 0;
                for (int j = start; j < i; j++) {
                    TextSpan piece = sorted.get(j);
                    if (text.charAt(offset) == ' ' && !piece.text().startsWith(" ")) {
                        positions[offset++] = sorted.get(j - 1).right();
                    }
                    for (int k = 0; k < piece.text().length(); k++) {
                        positions[offset++] = piece.xAt(k);
                    }
                }
            }
            merged.add(new TextSpan(text.toString(), first.x(), first.y(), right - first.x(), height,
                    fontSize, bold, positions));
        }
        return merged;
    }

    static List<TextSpan> spansInside(List<TextSpan> spans, Box box) {
        List<TextSpan> inside = new ArrayList<>();
        for (TextSpan span : spans) {
            float cx = span.x() + span.width() / 2f;
            float cy = span.y() + span.height() / 2f;
            if (cx >= box.x() - 2f && cx <= box.x() + box.width() + 2f
                    && cy >= box.y() - 2f && cy <= box.y() + box.height() + 2f) {
                inside.add(span);
            }
        }
        return inside;
    }

    static String findNearbyLabel(List<TextSpan> spans, Box box) {
        String best = "";
        float bestScore = Float.POSITIVE_INFINITY;
        for (TextSpan span : spans) {
            String candidate = cleanLabel(span.text());
            if (candidate.isEmpty() || candidate.length() > 24) {
                continue;
            }
            float verticalDiff = Math.abs(span.y() - (box.y() + box.height() * 0.3f));
            float horizontalGap = box.x() - span.right();
            if (verticalDiff <= Math.max(14f, box.height() * 0.6f) && horizontalGap >= -4f && horizontalGap <= 90f) {
                float score = horizontalGap + verticalDiff * 2f;
                if (score < bestScore) {
                    bestScore = score;
                    best = candidate;
                }
            }
            float aboveGap = box.y() - (span.y() + span.height());
            float alignDiff = Math.abs(span.x() - box.x());
            if (aboveGap >= -2f && aboveGap <= 22f && alignDiff <= 36f) {
                float score = Math.max(0f, aboveGap) + alignDiff * 1.5f + 10f;
                if (score < bestScore) {
                    bestScore = score;
                    best = candidate;
                }
            }
        }
        return best;
    }

    static boolean isOccupied(Box candidate, List<Box> occupied) {
        float cArea = candidate.width() * candidate.height();
        if (cArea <= 0) {
            return true;
        }
        for (Box other : occupied) {
            float ix1 = Math.max(candidate.x(), other.x());
            float iy1 = Math.max(candidate.y(), other.y());
            float ix2 = Math.min(candidate.x() + candidate.width(), other.x() + other.width());
            float iy2 = Math.min(candidate.y() + candidate.height(), other.y() + other.height());
            if (ix2 > ix1 && iy2 > iy1) {
                float inter = (ix2 - ix1) * (iy2 - iy1);
                float oArea = other.width() * other.height();
                if (inter / Math.min(cArea, oArea) >= 0.35f) {
                    return true;
                }
            }
        }
        return false;
    }

    static TextSpan findRightSameLineSpan(List<TextSpan> spans, Box box, float maxGap) {
        TextSpan best = null;
        float bestGap = Float.POSITIVE_INFINITY;
        for (TextSpan span : spans) {
            float dy = Math.abs((span.y() + span.height() / 2f) - (box.y() + box.height() / 2f));
            float gap = span.x() - (box.x() + box.width());
            if (dy <= 10f && gap >= -2f && gap <= maxGap && gap < bestGap) {
                bestGap = gap;
                best = span;
            }
        }
        return best;
    }

    static List<Float> clusterCoords(List<Float> raw, float tolerance) {
        if (raw.isEmpty()) {
            return List.of();
        }
        List<Float> sorted = new ArrayList<>(raw);
        Collections.sort(sorted);
        List<Float> clusters = new ArrayList<>();
        float sum = sorted.getFirst();
        int count = 1;
        float anchor = sum;
        for (int i = 1; i < sorted.size(); i++) {
            float val = sorted.get(i);
            if (val - anchor <= tolerance) {
                sum += val;
                count++;
                anchor = sum / count;
            } else {
                clusters.add(anchor);
                sum = val;
                count = 1;
                anchor = val;
            }
        }
        clusters.add(anchor);
        return clusters;
    }

    static boolean hasHorizontalWall(List<HLine> lines, float y, float x1, float x2) {
        float span = x2 - x1;
        if (span <= 0f) {
            return false;
        }
        float covered = 0f;
        for (HLine line : lines) {
            if (Math.abs(line.y() - y) <= 3.0f) {
                float overlap = Math.min(x2, line.x2()) - Math.max(x1, line.x1());
                if (overlap > 0f) {
                    covered += overlap;
                }
            }
        }
        return covered / span >= 0.65f;
    }

    static boolean hasVerticalWall(List<VLine> lines, float x, float y1, float y2) {
        float span = y2 - y1;
        if (span <= 0f) {
            return false;
        }
        float covered = 0f;
        for (VLine line : lines) {
            if (Math.abs(line.x() - x) <= 3.0f) {
                float overlap = Math.min(y2, line.y2()) - Math.max(y1, line.y1());
                if (overlap > 0f) {
                    covered += overlap;
                }
            }
        }
        return covered / span >= 0.65f;
    }

    private static float safeFontSize(TextRenderInfo info) {
        try {
            float raw = info.getFontSize();
            float rendered = renderedFontHeight(info);
            float resolved;
            if (rendered > 1f) {
                boolean rawMatchesRendered = Float.isFinite(raw) && raw > 0f
                        && Math.abs(raw - rendered) <= rendered * 0.25f;
                resolved = rawMatchesRendered ? raw : rendered;
            } else {
                resolved = (Float.isFinite(raw) && raw > 0f) ? raw : 10.5f;
            }
            return clamp(resolved, 6f, 48f);
        } catch (RuntimeException ignored) {
            return 10.5f;
        }
    }

    private static float renderedFontHeight(TextRenderInfo info) {
        LineSegment ascent = info.getAscentLine();
        LineSegment descent = info.getDescentLine();
        if (ascent == null || descent == null) {
            return 0f;
        }
        Vector a = ascent.getStartPoint();
        Vector d = descent.getStartPoint();
        if (a == null || d == null) {
            return 0f;
        }
        double dist = Math.hypot(a.get(Vector.I1) - d.get(Vector.I1), a.get(Vector.I2) - d.get(Vector.I2));
        return Double.isFinite(dist) ? (float) dist : 0f;
    }

    private static boolean isBoldText(TextRenderInfo info) {
        try {
            if (info.getTextRenderMode() == 2) {
                return true;
            }
            PdfFont font = info.getFont();
            if (font != null && font.getFontProgram() != null && font.getFontProgram().getFontNames() != null) {
                String name = font.getFontProgram().getFontNames().getFontName();
                if (name != null) {
                    String lower = name.toLowerCase(Locale.ROOT);
                    return lower.contains("bold") || lower.contains("heavy") || lower.contains("black")
                            || lower.contains("simhei");
                }
            }
        } catch (RuntimeException ignored) {
            return false;
        }
        return false;
    }
}
