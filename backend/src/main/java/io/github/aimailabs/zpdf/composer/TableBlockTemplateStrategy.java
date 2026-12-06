package io.github.aimailabs.zpdf.composer;

import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.MAX_CONTROLS;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.clamp;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.cleanLabel;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.firstNonBlank;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.inferVisualControlKind;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.round1;
import static io.github.aimailabs.zpdf.composer.TemplatePageGeometry.findNearbyLabel;
import static io.github.aimailabs.zpdf.composer.TemplatePageGeometry.isOccupied;
import static io.github.aimailabs.zpdf.composer.TemplatePageGeometry.spansInside;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
    private static final Pattern UNDERLINE_RUN = Pattern.compile("_{3,}");
    private static final Pattern CHECK_GLYPH = Pattern.compile("[□☐☑☒○◯]");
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

            var geometry = TemplatePageGeometry.collect(page, crop);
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

        // 0. 保留单元格内部的矢量下划线与分隔短线
        extractCellInnerLines(cellBox, innerHLines, innerVLines, checkSquares, blockLines);

        // 1. 复选框提取（矢量小方框与 □/☐/☑/☒ 字符）
        extractCellCheckboxes(cellBox, cellSpans, checkSquares, consumedSpans, innerOccupied, blockFields, fieldSeq);

        // 2. 文本内下划线占位符（例如：特此申请_____开工）
        extractCellInlineUnderlines(cellBox, cellSpans, consumedSpans, innerOccupied, blockTexts, blockFields,
                blockLines, fieldSeq);

        // 3. 格内矢量短横线（例如：项目经理________、日   期________）
        extractCellVectorUnderlines(cellBox, cellSpans, innerHLines, innerOccupied, blockFields, fieldSeq);

        // 4. 静态文本入块 + 冒号同行留白 / 意见类下方留白
        extractCellTextsAndPrompts(cellBox, cellSpans, consumedSpans, innerOccupied, blockTexts, blockFields, fieldSeq);

        // 5. 纯空白单元格：参考邻格名称填充整格填报项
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

    private static void extractCellCheckboxes(Box cellBox, List<TextSpan> cellSpans, List<Box> checkSquares,
            Set<TextSpan> consumedSpans, List<Box> innerOccupied, List<BlockField> blockFields, int[] fieldSeq) {
        // 1a. 矢量小方框
        for (Box sq : checkSquares) {
            if (!boxCenterInside(sq, cellBox) || isOccupied(sq, innerOccupied)) {
                continue;
            }
            TextSpan right = findRightSameLineSpan(cellSpans, sq, 180f);
            String caption = "";
            if (right != null && !consumedSpans.contains(right)) {
                caption = cleanLabel(right.text());
                consumedSpans.add(right);
            }
            float w = clamp(sq.width() + (caption.isEmpty() ? 6f : 12f + caption.length() * 11f), 20f,
                    cellBox.x() + cellBox.width() - sq.x() - 2f);
            Box cbBox = new Box(sq.x(), Math.max(cellBox.y() + 1f, sq.y() - 3f), w, 20f);
            innerOccupied.add(cbBox);
            String label = firstNonBlank(caption, "复选框 " + (fieldSeq[0] + 1));
            addBlockField(blockFields, cellBox, "checkbox_" + (++fieldSeq[0]), label, ControlKind.CHECKBOX,
                    cbBox.x(), cbBox.y(), cbBox.width(), cbBox.height(), Boolean.FALSE, 10.5f, caption);
        }

        // 1b. Unicode 复选框字符（□/☐/☑/☒）
        for (TextSpan span : cellSpans) {
            if (consumedSpans.contains(span)) {
                continue;
            }
            Matcher m = CHECK_GLYPH.matcher(span.text());
            if (!m.find()) {
                continue;
            }
            consumedSpans.add(span);
            String rest = cleanLabel(CHECK_GLYPH.matcher(span.text()).replaceAll(""));
            float spanRight = span.right();
            if (rest.isEmpty()) {
                TextSpan right = findRightSameLineSpan(cellSpans, span.box(), 140f);
                if (right != null && !consumedSpans.contains(right)) {
                    rest = cleanLabel(right.text());
                    spanRight = right.right();
                    consumedSpans.add(right);
                }
            }
            float availW = cellBox.x() + cellBox.width() - span.x() - 2f;
            float estW = Math.max(span.width(), spanRight - span.x()) + (rest.isEmpty() ? 4f : 14f);
            float w = clamp(Math.max(48f, estW), 20f, Math.max(20f, availW));
            Box cbBox = new Box(span.x(), Math.max(cellBox.y() + 1f, span.y() - 2f), w,
                    Math.max(18f, span.height() + 4f));
            if (isOccupied(cbBox, innerOccupied)) {
                continue;
            }
            innerOccupied.add(cbBox);
            boolean checked = span.text().contains("☑") || span.text().contains("☒");
            String label = firstNonBlank(rest, "复选框 " + (fieldSeq[0] + 1));
            addBlockField(blockFields, cellBox, "checkbox_" + (++fieldSeq[0]), label, ControlKind.CHECKBOX,
                    cbBox.x(), cbBox.y(), cbBox.width(), cbBox.height(), checked,
                    clamp(round1(span.fontSize()), 6f, 48f), rest);
        }
    }

    private static void extractCellInlineUnderlines(Box cellBox, List<TextSpan> cellSpans, Set<TextSpan> consumedSpans,
            List<Box> innerOccupied, List<BlockText> blockTexts, List<BlockField> blockFields,
            List<BlockLine> blockLines, int[] fieldSeq) {
        for (TextSpan span : cellSpans) {
            if (consumedSpans.contains(span)) {
                continue;
            }
            String text = span.text();
            Matcher m = UNDERLINE_RUN.matcher(text);
            if (!m.find()) {
                continue;
            }
            consumedSpans.add(span);
            int totalLen = Math.max(1, text.length());
            float spanFont = clamp(round1(span.fontSize()), 6f, 48f);

            // 使用前一段最后一个下划线前的静态文本、以及多个下划线分别生成字段
            int lastEnd = 0;
            String lastPrefixLabel = "";
            do {
                String before = text.substring(lastEnd, m.start());
                if (!before.isBlank()) {
                    float bx = span.x() + span.width() * ((float) lastEnd / totalLen);
                    float bw = Math.max(8f, span.width() * ((float) (m.start() - lastEnd) / totalLen));
                    addBlockText(blockTexts, cellBox, before.strip(), bx, span.y(), bw, span.height(),
                            spanFont, span.bold(), TextAlign.LEFT);
                    lastPrefixLabel = cleanLabel(before);
                }

                float fx = span.x() + span.width() * ((float) m.start() / totalLen);
                float fw = Math.max(40f, span.width() * ((float) (m.end() - m.start()) / totalLen));
                Box fieldBox = new Box(fx, Math.max(cellBox.y() + 1f, span.y() - 2f),
                        Math.min(fw, Math.max(20f, cellBox.x() + cellBox.width() - fx - 2f)),
                        Math.max(18f, span.height() + 4f));
                if (!isOccupied(fieldBox, innerOccupied)) {
                    innerOccupied.add(fieldBox);
                    String label = firstNonBlank(lastPrefixLabel, "填空项 " + (fieldSeq[0] + 1));
                    ControlKind kind = inferVisualControlKind(label, fieldBox.height());
                    addBlockField(blockFields, cellBox, "line_" + (++fieldSeq[0]), label, kind,
                            fieldBox.x(), fieldBox.y(), fieldBox.width(), fieldBox.height(), null, spanFont,
                            kind == ControlKind.SIGNATURE ? "签章处" : null);
                    float lineY = fieldBox.y() + fieldBox.height() - 2f;
                    addBlockLine(blockLines, cellBox, fieldBox.x(), lineY, fieldBox.x() + fieldBox.width(), lineY,
                            0.75f);
                }
                lastEnd = m.end();
            } while (m.find());

            if (lastEnd < text.length()) {
                String tail = text.substring(lastEnd);
                if (!tail.isBlank()) {
                    float tx = span.x() + span.width() * ((float) lastEnd / totalLen);
                    float tw = Math.max(8f, span.width() * ((float) (text.length() - lastEnd) / totalLen));
                    addBlockText(blockTexts, cellBox, tail.strip(), tx, span.y(), tw, span.height(),
                            spanFont, span.bold(), TextAlign.LEFT);
                }
            }
        }
    }

    private static void extractCellVectorUnderlines(Box cellBox, List<TextSpan> cellSpans, List<HLine> innerHLines,
            List<Box> innerOccupied, List<BlockField> blockFields, int[] fieldSeq) {
        for (HLine line : innerHLines) {
            float len = line.x2() - line.x1();
            if (len < 32f) {
                continue;
            }
            float midX = (line.x1() + line.x2()) / 2f;
            if (midX < cellBox.x() || midX > cellBox.x() + cellBox.width()
                    || line.y() < cellBox.y() || line.y() > cellBox.y() + cellBox.height()) {
                continue;
            }
            Box fieldBox = new Box(
                    Math.max(cellBox.x() + 2f, line.x1()),
                    Math.max(cellBox.y() + 1f, line.y() - 18f),
                    Math.min(len, Math.max(20f, cellBox.x() + cellBox.width() - line.x1() - 2f)),
                    20f);
            if (isOccupied(fieldBox, innerOccupied)) {
                continue;
            }
            // 上方 14pt 内无文字覆盖才视为手填下划线
            if (!spansInside(cellSpans, new Box(line.x1() + 4f, line.y() - 14f, Math.max(8f, len - 8f), 12f))
                    .isEmpty()) {
                continue;
            }
            String label = firstNonBlank(findLeftLabelForInnerLine(cellSpans, line), "填空项 " + (fieldSeq[0] + 1));
            ControlKind kind = inferVisualControlKind(label, 20f);
            innerOccupied.add(fieldBox);
            addBlockField(blockFields, cellBox, "uline_" + (++fieldSeq[0]), label, kind,
                    fieldBox.x(), fieldBox.y(), fieldBox.width(), fieldBox.height(), null, 10.5f,
                    kind == ControlKind.SIGNATURE ? "签章处" : null);
        }
    }

    private static void extractCellTextsAndPrompts(Box cellBox, List<TextSpan> cellSpans, Set<TextSpan> consumedSpans,
            List<Box> innerOccupied, List<BlockText> blockTexts, List<BlockField> blockFields, int[] fieldSeq) {
        for (int i = 0; i < cellSpans.size(); i++) {
            TextSpan span = cellSpans.get(i);
            if (consumedSpans.contains(span)) {
                continue;
            }
            String raw = span.text().trim();
            if (raw.isEmpty()) {
                continue;
            }
            float fontSize = clamp(round1(span.fontSize()), 6f, 48f);
            boolean soleOnLine = isSoleSpanOnLine(cellSpans, span);
            float cellCenter = cellBox.x() + cellBox.width() / 2f;
            float spanCenter = span.x() + span.width() / 2f;
            boolean centered = soleOnLine && Math.abs(spanCenter - cellCenter) <= cellBox.width() * 0.12f;

            addBlockText(blockTexts, cellBox, raw, span.x(), span.y(), span.width(), span.height(),
                    fontSize, span.bold(), centered ? TextAlign.CENTER : TextAlign.LEFT);

            if (!(raw.endsWith(":") || raw.endsWith("：")) || raw.length() > 24) {
                continue;
            }
            String label = cleanLabel(raw);
            if (label.isEmpty()) {
                continue;
            }

            // 同行右侧留白（如：项目名称：    文档编号：）
            float nextSameLineX = cellBox.x() + cellBox.width() - 4f;
            for (TextSpan other : cellSpans) {
                if (other != span && Math.abs(other.y() - span.y()) <= 8f && other.x() > span.right()) {
                    nextSameLineX = Math.min(nextSameLineX, other.x() - 6f);
                }
            }
            float rightBlank = nextSameLineX - (span.right() + 4f);
            if (rightBlank >= 48f) {
                float fx = span.right() + 4f;
                float fy = Math.max(cellBox.y() + 1f, span.y() - 2f);
                float fh = clamp(Math.max(18f, span.height() + 4f), 16f,
                        Math.max(16f, cellBox.y() + cellBox.height() - fy - 2f));
                Box fieldBox = new Box(fx, fy, rightBlank, fh);
                if (!isOccupied(fieldBox, innerOccupied)) {
                    ControlKind kind = inferVisualControlKind(label, fh);
                    innerOccupied.add(fieldBox);
                    addBlockField(blockFields, cellBox, "prompt_" + (++fieldSeq[0]), label, kind,
                            fieldBox.x(), fieldBox.y(), fieldBox.width(), fieldBox.height(), null, 10.5f,
                            kind == ControlKind.SIGNATURE ? "签章处" : null);
                    continue;
                }
            }

            // 意见/备注/说明类标签下方大留白
            if (isMultilinePromptLabel(label)) {
                float nextLineY = cellBox.y() + cellBox.height() - 4f;
                for (TextSpan other : cellSpans) {
                    if (other != span && other.y() > span.y() + span.height() - 2f) {
                        nextLineY = Math.min(nextLineY, other.y() - 4f);
                    }
                }
                float startY = span.y() + span.height() + 4f;
                float bottomBlank = nextLineY - startY;
                if (bottomBlank >= 32f) {
                    float fx = Math.max(cellBox.x() + 4f, span.x());
                    float fw = Math.max(40f, cellBox.x() + cellBox.width() - fx - 6f);
                    Box areaBox = new Box(fx, startY, fw, bottomBlank);
                    if (!isOccupied(areaBox, innerOccupied)) {
                        innerOccupied.add(areaBox);
                        addBlockField(blockFields, cellBox, "area_" + (++fieldSeq[0]), label, ControlKind.TEXTAREA,
                                areaBox.x(), areaBox.y(), areaBox.width(), areaBox.height(), null, 10f, null);
                    }
                }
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
        out.add(new BlockText(text, round1(relX), round1(relY), round1(relW), round1(relH), fontSize, bold, align));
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

    private static boolean boxCenterInside(Box inner, Box outer) {
        float cx = inner.x() + inner.width() / 2f;
        float cy = inner.y() + inner.height() / 2f;
        return cx >= outer.x() - 2f && cx <= outer.x() + outer.width() + 2f
                && cy >= outer.y() - 2f && cy <= outer.y() + outer.height() + 2f;
    }

    private static boolean isSoleSpanOnLine(List<TextSpan> spans, TextSpan target) {
        for (TextSpan other : spans) {
            if (other != target && Math.abs(other.y() - target.y()) <= 6f) {
                return false;
            }
        }
        return true;
    }

    private static boolean isMultilinePromptLabel(String label) {
        return label.contains("意见") || label.contains("备注") || label.contains("说明")
                || label.contains("原因") || label.contains("描述") || label.contains("内容");
    }

    private static TextSpan findRightSameLineSpan(List<TextSpan> spans, Box box, float maxGap) {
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

    private static String findLeftLabelForInnerLine(List<TextSpan> spans, HLine line) {
        TextSpan nearest = null;
        float bestGap = Float.POSITIVE_INFINITY;
        for (TextSpan span : spans) {
            float dy = Math.abs((span.y() + span.height() * 0.8f) - line.y());
            float gap = line.x1() - span.right();
            if (dy <= 10f && gap >= -4f && gap <= 32f && gap < bestGap) {
                String candidate = cleanLabel(span.text());
                if (!candidate.isEmpty() && candidate.length() <= 24) {
                    bestGap = gap;
                    nearest = span;
                }
            }
        }
        if (nearest == null) {
            return "";
        }
        // 兼容“日   期”等宽距单字拆分标签：向左合并同行短汉字片段
        String combined = cleanLabel(nearest.text());
        TextSpan cursor = nearest;
        while (combined.length() <= 4) {
            TextSpan leftChar = null;
            float minLeftGap = Float.POSITIVE_INFINITY;
            for (TextSpan candidate : spans) {
                if (candidate == cursor) {
                    continue;
                }
                float dy = Math.abs(candidate.y() - cursor.y());
                float gap = cursor.x() - candidate.right();
                String txt = cleanLabel(candidate.text());
                if (dy <= 6f && gap >= 0f && gap <= 36f && gap < minLeftGap
                        && !txt.isEmpty() && txt.length() <= 2
                        && !candidate.text().contains(":") && !candidate.text().contains("：")) {
                    minLeftGap = gap;
                    leftChar = candidate;
                }
            }
            if (leftChar == null) {
                break;
            }
            combined = cleanLabel(leftChar.text()) + combined;
            cursor = leftChar;
        }
        return combined;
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
                String cleaned = cleanLabel(CHECK_GLYPH.matcher(span.text()).replaceAll(""))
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

    private static List<Float> clusterCoords(List<Float> raw, float tolerance) {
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

    private static boolean hasHorizontalWall(List<HLine> lines, float y, float x1, float x2) {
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

    private static boolean hasVerticalWall(List<VLine> lines, float x, float y1, float y2) {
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
}
