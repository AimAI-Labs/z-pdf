package io.github.aimailabs.zpdf.composer;

import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.MAX_CONTROLS;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.clamp;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.cleanLabel;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.firstNonBlank;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.inferVisualControlKind;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.round1;
import static io.github.aimailabs.zpdf.composer.TemplatePageGeometry.clusterCoords;
import static io.github.aimailabs.zpdf.composer.TemplatePageGeometry.findNearbyLabel;
import static io.github.aimailabs.zpdf.composer.TemplatePageGeometry.hasHorizontalWall;
import static io.github.aimailabs.zpdf.composer.TemplatePageGeometry.hasVerticalWall;
import static io.github.aimailabs.zpdf.composer.TemplatePageGeometry.spansInside;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfPage;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.BlockField;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.BlockLine;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.BlockText;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ControlKind;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.LabelPosition;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParsedControl;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParsedPage;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.TextAlign;
import io.github.aimailabs.zpdf.composer.TemplatePageGeometry.Box;
import io.github.aimailabs.zpdf.composer.TemplatePageGeometry.HLine;
import io.github.aimailabs.zpdf.composer.TemplatePageGeometry.TextSpan;
import io.github.aimailabs.zpdf.composer.TemplatePageGeometry.VLine;

/**
 * 按表格框线拆解模板：每个闭合表格单元格保留外边框、内部静态文本与子交互域，作为整体可复用的 TABLE_BLOCK 控件。
 */
final class TableBlockTemplateStrategy implements TemplateParsingStrategy {
    private static final int MAX_BLOCK_TEXTS = 200;
    private static final int MAX_BLOCK_FIELDS = 60;
    private static final int MAX_BLOCK_LINES = 200;
    private static final float ORTHO_TOL = 6.0f;

    @Override
    public Result parse(PdfDocument document, List<ParsedPage> pages) {
        List<ParsedControl> all = new ArrayList<>();
        int[] blockSeq = { 0 };
        int[] fieldSeq = { 0 };

        for (int pageNumber = 1; pageNumber <= document.getNumberOfPages(); pageNumber++) {
            if (all.size() >= MAX_CONTROLS) {
                break;
            }
            PdfPage page = document.getPage(pageNumber);
            Rectangle crop = page.getCropBox();
            float pageW = crop.getWidth();
            float pageH = crop.getHeight();

            var geometry = TemplatePageGeometry.collectLayout(page, crop);
            List<HLine> mergedH = mergeHLines(geometry.hLines());
            List<VLine> mergedV = mergeVLines(geometry.vLines());
            if (mergedH.size() < 2 || mergedV.size() < 2) {
                continue;
            }

            // 步骤 A：分离表格框线与格内悬空短横线
            LineSplit split = splitTableLines(mergedH, mergedV);
            if (split.tableHLines().size() < 2 || split.tableVLines().size() < 2) {
                continue;
            }

            // 步骤 B：网格聚类与合并单元格恢复
            List<Cell> cells = buildTableCells(pageW, pageH, geometry.spans(), split.tableHLines(), split.tableVLines());
            if (cells.isEmpty()) {
                continue;
            }

            List<ParsedControl> pageBlocks = new ArrayList<>();
            for (Cell cell : cells) {
                if (all.size() + pageBlocks.size() >= MAX_CONTROLS) {
                    break;
                }
                ParsedControl block = buildBlockForCell(pageNumber, cell, cells, geometry.spans(), split.innerHLines(),
                        split.innerVLines(), geometry.checkSquares(), blockSeq, fieldSeq);
                pageBlocks.add(block);
            }

            pageBlocks.sort(Comparator.comparingDouble(ParsedControl::y).thenComparingDouble(ParsedControl::x));
            for (ParsedControl block : pageBlocks) {
                if (all.size() >= MAX_CONTROLS) {
                    break;
                }
                all.add(block);
            }
        }
        return new Result(pages, all);
    }

    private record LineSplit(List<HLine> tableHLines, List<HLine> innerHLines, List<VLine> tableVLines,
            List<VLine> innerVLines) {
    }

    private record Cell(int r1, int r2, int c1, int c2, Box box, List<TextSpan> insideSpans) {
    }

    private static List<HLine> mergeHLines(List<HLine> raw) {
        if (raw.isEmpty()) {
            return List.of();
        }
        List<HLine> sorted = new ArrayList<>(raw);
        sorted.sort(Comparator.comparingDouble(HLine::y).thenComparingDouble(HLine::x1));
        List<HLine> merged = new ArrayList<>();
        for (HLine line : sorted) {
            boolean combined = false;
            for (int i = merged.size() - 1; i >= 0; i--) {
                HLine prev = merged.get(i);
                if (Math.abs(line.y() - prev.y()) > 0.8f) {
                    if (line.y() - prev.y() > 0.8f) {
                        break;
                    }
                    continue;
                }
                if (line.x1() <= prev.x2() + 3.0f && line.x2() >= prev.x1() - 3.0f) {
                    merged.set(i, new HLine((prev.y() + line.y()) / 2f, Math.min(prev.x1(), line.x1()),
                            Math.max(prev.x2(), line.x2())));
                    combined = true;
                    break;
                }
            }
            if (!combined) {
                merged.add(line);
            }
        }
        return merged;
    }

    private static List<VLine> mergeVLines(List<VLine> raw) {
        if (raw.isEmpty()) {
            return List.of();
        }
        List<VLine> sorted = new ArrayList<>(raw);
        sorted.sort(Comparator.comparingDouble(VLine::x).thenComparingDouble(VLine::y1));
        List<VLine> merged = new ArrayList<>();
        for (VLine line : sorted) {
            boolean combined = false;
            for (int i = merged.size() - 1; i >= 0; i--) {
                VLine prev = merged.get(i);
                if (Math.abs(line.x() - prev.x()) > 0.8f) {
                    if (line.x() - prev.x() > 0.8f) {
                        break;
                    }
                    continue;
                }
                if (line.y1() <= prev.y2() + 3.0f && line.y2() >= prev.y1() - 3.0f) {
                    merged.set(i, new VLine((prev.x() + line.x()) / 2f, Math.min(prev.y1(), line.y1()),
                            Math.max(prev.y2(), line.y2())));
                    combined = true;
                    break;
                }
            }
            if (!combined) {
                merged.add(line);
            }
        }
        return merged;
    }

    private static LineSplit splitTableLines(List<HLine> mergedH, List<VLine> mergedV) {
        List<HLine> tableH = new ArrayList<>();
        List<HLine> innerH = new ArrayList<>();

        for (HLine h : mergedH) {
            boolean leftTouch = touchesAnyVLine(h.x1(), h.y(), mergedV);
            boolean rightTouch = touchesAnyVLine(h.x2(), h.y(), mergedV);
            if (leftTouch && rightTouch) {
                tableH.add(h);
            } else {
                innerH.add(h);
            }
        }

        if (tableH.size() < 2) {
            // 放宽兜底：部分导出器外框闭合精度略低时，长度>=36pt且至少一端接触竖线也纳入框线
            tableH.clear();
            innerH.clear();
            for (HLine h : mergedH) {
                boolean touch = touchesAnyVLine(h.x1(), h.y(), mergedV) || touchesAnyVLine(h.x2(), h.y(), mergedV);
                if (touch && (h.x2() - h.x1()) >= 36f) {
                    tableH.add(h);
                } else {
                    innerH.add(h);
                }
            }
        }

        List<VLine> tableV = new ArrayList<>();
        List<VLine> innerV = new ArrayList<>();
        for (VLine v : mergedV) {
            if (touchesAnyHLine(v.x(), v.y1(), tableH) && touchesAnyHLine(v.x(), v.y2(), tableH)) {
                tableV.add(v);
            } else {
                innerV.add(v);
            }
        }
        if (tableV.size() < 2) {
            tableV = mergedV;
            innerV = List.of();
        }
        return new LineSplit(tableH, innerH, tableV, innerV);
    }

    private static boolean touchesAnyVLine(float px, float py, List<VLine> vLines) {
        for (VLine v : vLines) {
            if (Math.abs(v.x() - px) <= ORTHO_TOL && py >= v.y1() - ORTHO_TOL && py <= v.y2() + ORTHO_TOL) {
                return true;
            }
        }
        return false;
    }

    private static boolean touchesAnyHLine(float px, float py, List<HLine> hLines) {
        for (HLine h : hLines) {
            if (Math.abs(h.y() - py) <= ORTHO_TOL && px >= h.x1() - ORTHO_TOL && px <= h.x2() + ORTHO_TOL) {
                return true;
            }
        }
        return false;
    }

    private static List<Cell> buildTableCells(float pageW, float pageH, List<TextSpan> spans,
            List<HLine> tableHLines, List<VLine> tableVLines) {
        List<Float> ys = clusterCoords(tableHLines.stream().map(HLine::y).toList(), 3.0f);
        List<Float> xs = clusterCoords(tableVLines.stream().map(VLine::x).toList(), 3.0f);
        if (ys.size() < 2 || xs.size() < 2 || ys.size() > 140 || xs.size() > 80) {
            return List.of();
        }

        int rows = ys.size() - 1;
        int cols = xs.size() - 1;
        boolean[][] visited = new boolean[rows][cols];
        List<Cell> cells = new ArrayList<>();

        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                if (visited[r][c]) {
                    continue;
                }
                int endC = c;
                while (endC + 1 < cols && !hasVerticalWall(tableVLines, xs.get(endC + 1), ys.get(r), ys.get(r + 1))) {
                    endC++;
                }
                int endR = r;
                while (endR + 1 < rows
                        && !hasHorizontalWall(tableHLines, ys.get(endR + 1), xs.get(c), xs.get(endC + 1))) {
                    endR++;
                }
                for (int rr = r; rr <= endR; rr++) {
                    for (int cc = c; cc <= endC; cc++) {
                        visited[rr][cc] = true;
                    }
                }
                float left = xs.get(c);
                float right = xs.get(endC + 1);
                float top = ys.get(r);
                float bottom = ys.get(endR + 1);
                float w = right - left;
                float h = bottom - top;
                if (w < 24f || h < 14f || w > pageW * 0.98f || h > pageH * 0.92f) {
                    continue;
                }
                int edges = 0;
                if (hasHorizontalWall(tableHLines, top, left, right)) {
                    edges++;
                }
                if (hasHorizontalWall(tableHLines, bottom, left, right)) {
                    edges++;
                }
                if (hasVerticalWall(tableVLines, left, top, bottom)) {
                    edges++;
                }
                if (hasVerticalWall(tableVLines, right, top, bottom)) {
                    edges++;
                }
                if (edges < 3) {
                    continue;
                }

                Box box = new Box(Math.max(0f, left), Math.max(0f, top), w, h);
                List<TextSpan> inside = new ArrayList<>(spansInside(spans, box));
                inside.sort(Comparator.comparingDouble(TextSpan::y).thenComparingDouble(TextSpan::x));
                cells.add(new Cell(r, endR, c, endC, box, inside));
            }
        }
        return cells;
    }

    private static ParsedControl buildBlockForCell(int pageNumber, Cell cell, List<Cell> allCells,
            List<TextSpan> allSpans, List<HLine> innerHLines, List<VLine> innerVLines, List<Box> checkSquares,
            int[] blockSeq, int[] fieldSeq) {
        Box cellBox = cell.box();
        List<TextSpan> cellSpans = cell.insideSpans();
        Set<TextSpan> consumedSpans = new HashSet<>();
        List<Box> innerOccupied = new ArrayList<>();
        List<BlockText> blockTexts = new ArrayList<>();
        List<BlockField> blockFields = new ArrayList<>();
        List<BlockLine> blockLines = new ArrayList<>();

        // 保留单元格内部的矢量下划线与分隔短线
        extractCellInnerLines(cellBox, innerHLines, innerVLines, checkSquares, blockLines);

        // 方框旁的文字保留为静态文本，避免整行被第一个方框吞掉或重复绘制。
        for (var check : VisualFieldDetector.checks(cellBox, cellSpans, checkSquares, consumedSpans)) {
            Box box = check.box();
            innerOccupied.add(box);
            String label = firstNonBlank(check.caption(), "复选框 " + (fieldSeq[0] + 1));
            addBlockField(blockFields, cellBox, "checkbox_" + (++fieldSeq[0]), label, ControlKind.CHECKBOX,
                    box.x(), box.y(), box.width(), box.height(), check.checked(), 10.5f, null);
        }
        for (var field : VisualFieldDetector.fields(cellBox, List.of(), cellSpans, innerHLines, innerOccupied,
                consumedSpans, true)) {
            Box box = field.box();
            String label = firstNonBlank(field.label(), "填空项 " + (fieldSeq[0] + 1));
            addBlockField(blockFields, cellBox, field.prefix() + "_" + (++fieldSeq[0]), label, field.kind(),
                    box.x(), box.y(), box.width(), box.height(), null, 10.5f,
                    field.kind() == ControlKind.SIGNATURE ? "签章处" : null);
            if ("line".equals(field.prefix())) {
                addBlockLine(blockLines, cellBox, box.x(), box.bottom(), box.right(), box.bottom(), 0.75f);
            }
        }
        for (TextSpan span : cellSpans) {
            if (!consumedSpans.contains(span)) {
                boolean centered = isSoleSpanOnLine(cellSpans, span)
                        && Math.abs(span.x() + span.width() / 2f - cellBox.x() - cellBox.width() / 2f)
                        <= cellBox.width() * 0.12f;
                addBlockText(blockTexts, cellBox, span.text().strip(), span.x(), span.y(), span.width(), span.height(),
                        clamp(round1(span.fontSize()), 6f, 48f), span.bold(), centered ? TextAlign.CENTER : TextAlign.LEFT);
            }
        }

        // 纯空白单元格：参考邻格名称填充整格填报项
        if (cellSpans.isEmpty() && blockFields.isEmpty()) {
            String neighborLabel = resolveNeighborLabel(allCells, allSpans, cell);
            String finalLabel = firstNonBlank(neighborLabel, "填写项 " + (fieldSeq[0] + 1));
            ControlKind kind = inferVisualControlKind(finalLabel, cellBox.height());
            float padX = Math.min(3f, cellBox.width() * 0.08f);
            float padY = Math.min(3f, cellBox.height() * 0.1f);
            float fw = Math.max(16f, cellBox.width() - padX * 2f);
            float fh = Math.max(14f, cellBox.height() - padY * 2f);
            addBlockField(blockFields, cellBox, "cell_" + (++fieldSeq[0]), finalLabel, kind,
                    cellBox.x() + padX, cellBox.y() + padY, fw, fh, null, 10.5f,
                    kind == ControlKind.SIGNATURE ? "签章处" : null);
        }

        String blockLabel = resolveBlockLabel(cell, allCells, allSpans, cellSpans, blockSeq[0] + 1);
        int seq = ++blockSeq[0];
        return new ParsedControl(
                "tbl-" + pageNumber + "-" + seq,
                "table_block_" + seq,
                blockLabel,
                ControlKind.TABLE_BLOCK,
                pageNumber,
                round1(cellBox.x()),
                round1(cellBox.y()),
                round1(cellBox.width()),
                round1(cellBox.height()),
                null,
                false,
                false,
                null,
                10.5f,
                false,
                TextAlign.LEFT,
                LabelPosition.NONE,
                null,
                null,
                null,
                null,
                0.75f,
                blockTexts,
                blockFields,
                blockLines);
    }

    private static void extractCellInnerLines(Box cellBox, List<HLine> innerHLines, List<VLine> innerVLines,
            List<Box> checkSquares, List<BlockLine> out) {
        float left = cellBox.x();
        float top = cellBox.y();
        float right = left + cellBox.width();
        float bottom = top + cellBox.height();

        for (HLine line : innerHLines) {
            if (out.size() >= MAX_BLOCK_LINES) {
                return;
            }
            if (line.x2() - line.x1() < 16f) {
                continue;
            }
            float midX = (line.x1() + line.x2()) / 2f;
            if (midX < left || midX > right || line.y() <= top + 0.8f || line.y() >= bottom - 0.8f) {
                continue;
            }
            addBlockLine(out, cellBox, line.x1(), line.y(), line.x2(), line.y(), 0.75f);
        }

        for (VLine line : innerVLines) {
            if (out.size() >= MAX_BLOCK_LINES) {
                return;
            }
            if (line.y2() - line.y1() < 16f) {
                continue;
            }
            float midY = (line.y1() + line.y2()) / 2f;
            if (midY < top || midY > bottom || line.x() <= left + 0.8f || line.x() >= right - 0.8f) {
                continue;
            }
            boolean insideCheckSquare = false;
            for (Box sq : checkSquares) {
                if (line.x() >= sq.x() - 2f && line.x() <= sq.x() + sq.width() + 2f
                        && midY >= sq.y() - 2f && midY <= sq.y() + sq.height() + 2f) {
                    insideCheckSquare = true;
                    break;
                }
            }
            if (!insideCheckSquare) {
                addBlockLine(out, cellBox, line.x(), line.y1(), line.x(), line.y2(), 0.75f);
            }
        }
    }

    private static void addBlockText(List<BlockText> out, Box cellBox, String text, float absX, float absY,
            float width, float height, float fontSize, boolean bold, TextAlign align) {
        if (out.size() >= MAX_BLOCK_TEXTS || text.isBlank()) {
            return;
        }
        float relX = clamp(absX - cellBox.x(), 0f, Math.max(0f, cellBox.width() - 4f));
        float relY = clamp(absY - cellBox.y(), 0f, Math.max(0f, cellBox.height() - 4f));
        float relW = clamp(width, 4f, Math.max(4f, cellBox.width() - relX));
        float relH = clamp(height, 6f, Math.max(6f, cellBox.height() - relY));
        out.add(new BlockText(text, round1(relX), round1(relY), round1(relW), round1(relH), fontSize, bold,
                align, null));
    }

    private static void addBlockField(List<BlockField> out, Box cellBox, String name, String label, ControlKind kind,
            float absX, float absY, float width, float height, Object defaultValue, Float fontSize, String placeholder) {
        if (out.size() >= MAX_BLOCK_FIELDS) {
            return;
        }
        float relX = clamp(absX - cellBox.x(), 0f, Math.max(0f, cellBox.width() - 8f));
        float relY = clamp(absY - cellBox.y(), 0f, Math.max(0f, cellBox.height() - 8f));
        float relW = clamp(width, 8f, Math.max(8f, cellBox.width() - relX));
        float relH = clamp(height, 8f, Math.max(8f, cellBox.height() - relY));
        out.add(new BlockField(name, label, kind, round1(relX), round1(relY), round1(relW), round1(relH),
                defaultValue, fontSize, placeholder));
    }

    private static void addBlockLine(List<BlockLine> out, Box cellBox, float absX1, float absY1, float absX2,
            float absY2, float lineWidth) {
        if (out.size() >= MAX_BLOCK_LINES) {
            return;
        }
        float x1 = clamp(absX1 - cellBox.x(), 0f, cellBox.width());
        float y1 = clamp(absY1 - cellBox.y(), 0f, cellBox.height());
        float x2 = clamp(absX2 - cellBox.x(), 0f, cellBox.width());
        float y2 = clamp(absY2 - cellBox.y(), 0f, cellBox.height());
        if (Math.hypot(x2 - x1, y2 - y1) < 8f) {
            return;
        }
        out.add(new BlockLine(round1(x1), round1(y1), round1(x2), round1(y2), lineWidth));
    }

    private static boolean isSoleSpanOnLine(List<TextSpan> spans, TextSpan target) {
        for (TextSpan other : spans) {
            if (other != target && Math.abs(other.y() - target.y()) <= 6f) {
                return false;
            }
        }
        return true;
    }

    private static String resolveNeighborLabel(List<Cell> allCells, List<TextSpan> allSpans, Cell target) {
        Box box = target.box();
        Cell leftNeighbor = null;
        float leftDist = Float.POSITIVE_INFINITY;
        Cell topNeighbor = null;
        float topDist = Float.POSITIVE_INFINITY;

        for (Cell c : allCells) {
            if (c == target || c.insideSpans().isEmpty()) {
                continue;
            }
            float yOverlap = Math.min(c.box().y() + c.box().height(), box.y() + box.height())
                    - Math.max(c.box().y(), box.y());
            float hGap = box.x() - (c.box().x() + c.box().width());
            if (yOverlap >= 6f && hGap >= -4f && hGap <= 8f && hGap < leftDist) {
                leftDist = hGap;
                leftNeighbor = c;
            }
            float xOverlap = Math.min(c.box().x() + c.box().width(), box.x() + box.width())
                    - Math.max(c.box().x(), box.x());
            float vGap = box.y() - (c.box().y() + c.box().height());
            if (xOverlap >= 10f && vGap >= -4f && vGap <= 8f && vGap < topDist) {
                topDist = vGap;
                topNeighbor = c;
            }
        }
        if (leftNeighbor != null) {
            String t = cleanLabel(leftNeighbor.insideSpans().getFirst().text());
            if (!t.isEmpty() && t.length() <= 24) {
                return t;
            }
        }
        if (topNeighbor != null) {
            String t = cleanLabel(topNeighbor.insideSpans().getFirst().text());
            if (!t.isEmpty() && t.length() <= 24) {
                return t;
            }
        }
        return cleanLabel(findNearbyLabel(allSpans, box));
    }

    private static String resolveBlockLabel(Cell cell, List<Cell> allCells, List<TextSpan> allSpans,
            List<TextSpan> cellSpans, int index) {
        if (!cellSpans.isEmpty()) {
            List<String> parts = new ArrayList<>();
            float firstY = cellSpans.getFirst().y();
            for (TextSpan span : cellSpans) {
                String cleaned = cleanLabel(VisualFieldDetector.CHECK_GLYPH.matcher(span.text()).replaceAll(""))
                        .replaceAll("_{3,}", "").trim();
                if (cleaned.isEmpty()) {
                    continue;
                }
                if (parts.isEmpty()) {
                    parts.add(cleaned);
                } else if (parts.size() == 1 && Math.abs(span.y() - firstY) <= 6f && cleaned.length() <= 14) {
                    parts.add(cleaned);
                    break;
                } else {
                    break;
                }
            }
            if (!parts.isEmpty()) {
                String joined = String.join(" / ", parts);
                return joined.length() > 28 ? joined.substring(0, 28) : joined;
            }
        }
        String neighbor = resolveNeighborLabel(allCells, allSpans, cell);
        if (!neighbor.isEmpty()) {
            return neighbor.length() > 28 ? neighbor.substring(0, 28) : neighbor;
        }
        return "表格区块 " + index;
    }
}
