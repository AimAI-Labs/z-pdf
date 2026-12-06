package io.github.aimailabs.zpdf.composer;

import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.cleanLabel;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.firstNonBlank;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.inferVisualControlKind;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.round1;
import static io.github.aimailabs.zpdf.composer.TemplatePageGeometry.findNearbyLabel;
import static io.github.aimailabs.zpdf.composer.TemplatePageGeometry.isOccupied;
import static io.github.aimailabs.zpdf.composer.TemplatePageGeometry.spansInside;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import io.github.aimailabs.zpdf.composer.PdfComposerModels.ControlKind;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.LabelPosition;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParsedControl;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.TextAlign;
import io.github.aimailabs.zpdf.composer.TemplatePageGeometry.Box;
import io.github.aimailabs.zpdf.composer.TemplatePageGeometry.HLine;
import io.github.aimailabs.zpdf.composer.TemplatePageGeometry.TextSpan;
import io.github.aimailabs.zpdf.composer.TemplatePageGeometry.VLine;

final class VisualTableDetector {
    static void detect(int pageNumber, float pageW, float pageH, List<TextSpan> spans,
            List<HLine> hLines, List<VLine> vLines, List<Box> occupied, List<ParsedControl> out, int[] seq) {
        if (hLines.size() < 2 || vLines.size() < 2) {
            return;
        }
        List<Float> ys = clusterCoords(hLines.stream().map(HLine::y).toList(), 2.5f);
        List<Float> xs = clusterCoords(vLines.stream().map(VLine::x).toList(), 2.5f);
        if (ys.size() < 2 || xs.size() < 2 || ys.size() > 140 || xs.size() > 80) {
            return;
        }

        int rows = ys.size() - 1;
        int cols = xs.size() - 1;
        boolean[][] visited = new boolean[rows][cols];
        List<TableCell> cells = new ArrayList<>();

        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                if (visited[r][c]) {
                    continue;
                }
                int endC = c;
                while (endC + 1 < cols && !hasVerticalWall(vLines, xs.get(endC + 1), ys.get(r), ys.get(r + 1))) {
                    endC++;
                }
                int endR = r;
                while (endR + 1 < rows && !hasHorizontalWall(hLines, ys.get(endR + 1), xs.get(c), xs.get(endC + 1))) {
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
                if (w < 20f || h < 12f || w > pageW * 0.98f || h > pageH * 0.9f) {
                    continue;
                }
                // 至少要有3条边可见才视为表格单元
                int edges = 0;
                if (hasHorizontalWall(hLines, top, left, right)) edges++;
                if (hasHorizontalWall(hLines, bottom, left, right)) edges++;
                if (hasVerticalWall(vLines, left, top, bottom)) edges++;
                if (hasVerticalWall(vLines, right, top, bottom)) edges++;
                if (edges < 3) {
                    continue;
                }

                Box box = new Box(left, top, w, h);
                List<TextSpan> inside = spansInside(spans, box);
                String text = joinSpansText(inside);
                cells.add(new TableCell(r, endR, c, endC, box, inside, text));
            }
        }

        if (cells.isEmpty()) {
            return;
        }

        for (TableCell cell : cells) {
            Box box = cell.box();
            if (isOccupied(box, occupied)) {
                continue;
            }

            if (cell.text().isEmpty()) {
                // 空白表格单元格：尝试从左侧或正上方邻格寻找标签
                TableCell leftNeighbor = findLeftNeighbor(cells, cell);
                TableCell topNeighbor = findTopNeighbor(cells, cell);
                String label = "";
                if (leftNeighbor != null && !leftNeighbor.text().isEmpty() && leftNeighbor.text().length() <= 24) {
                    label = cleanLabel(leftNeighbor.text());
                } else if (topNeighbor != null && !topNeighbor.text().isEmpty() && topNeighbor.text().length() <= 24) {
                    label = cleanLabel(topNeighbor.text());
                }
                if (label.isEmpty()) {
                    label = cleanLabel(findNearbyLabel(spans, box));
                }
                if (label.isEmpty() && box.width() < 45f && box.height() < 26f) {
                    continue;
                }

                ControlKind kind = inferVisualControlKind(label, box.height());
                String finalLabel = firstNonBlank(label, "填写项 " + (seq[0] + 1));
                float padX = Math.min(3f, box.width() * 0.08f);
                float padY = Math.min(3f, box.height() * 0.1f);
                Box fieldBox = new Box(box.x() + padX, box.y() + padY, Math.max(16f, box.width() - padX * 2f),
                        Math.max(14f, box.height() - padY * 2f));
                occupied.add(box);
                out.add(new ParsedControl(
                        "vis-" + pageNumber + "-" + (++seq[0]),
                        "cell_" + seq[0],
                        finalLabel,
                        kind,
                        pageNumber,
                        round1(fieldBox.x()),
                        round1(fieldBox.y()),
                        round1(fieldBox.width()),
                        round1(fieldBox.height()),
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
                        kind == ControlKind.SIGNATURE ? "签章处" : null,
                        null,
                        null,
                        null,
                        null));
            } else if (cell.inside().size() <= 2 && cell.text().length() <= 20) {
                // 单元格内含短提示词 + 留白区（例如“审批意见：\n\n”或“签字：”）
                TextSpan firstSpan = cell.inside().getFirst();
                String raw = cell.text();
                boolean hasColon = raw.endsWith(":") || raw.endsWith("：");
                float rightBlank = (box.x() + box.width()) - firstSpan.right();
                float bottomBlank = (box.y() + box.height()) - (firstSpan.y() + firstSpan.height());

                if (box.height() >= 48f && bottomBlank >= 28f) {
                    String label = cleanLabel(raw);
                    ControlKind kind = inferVisualControlKind(label, bottomBlank);
                    Box area = new Box(box.x() + 4f, firstSpan.y() + firstSpan.height() + 4f,
                            Math.max(24f, box.width() - 8f), Math.max(20f, bottomBlank - 8f));
                    occupied.add(box);
                    out.add(new ParsedControl(
                            "vis-" + pageNumber + "-" + (++seq[0]),
                            "area_" + seq[0],
                            firstNonBlank(label, "文本域"),
                            kind,
                            pageNumber,
                            round1(area.x()),
                            round1(area.y()),
                            round1(area.width()),
                            round1(area.height()),
                            null,
                            false,
                            false,
                            null,
                            10f,
                            false,
                            TextAlign.LEFT,
                            LabelPosition.NONE,
                            null,
                            null,
                            null,
                            kind == ControlKind.SIGNATURE ? "签章处" : null,
                            null,
                            null,
                            null,
                            null));
                } else if (hasColon && rightBlank >= 48f) {
                    String label = cleanLabel(raw);
                    ControlKind kind = inferVisualControlKind(label, box.height());
                    Box area = new Box(firstSpan.right() + 4f, box.y() + 3f,
                            Math.max(24f, rightBlank - 8f), Math.max(16f, box.height() - 6f));
                    occupied.add(box);
                    out.add(new ParsedControl(
                            "vis-" + pageNumber + "-" + (++seq[0]),
                            "field_" + seq[0],
                            firstNonBlank(label, "输入项"),
                            kind,
                            pageNumber,
                            round1(area.x()),
                            round1(area.y()),
                            round1(area.width()),
                            round1(area.height()),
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
                            kind == ControlKind.SIGNATURE ? "签章处" : null,
                            null,
                            null,
                            null,
                            null));
                }
            }
        }
    }

    private record TableCell(int r1, int r2, int c1, int c2, Box box, List<TextSpan> inside, String text) {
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
        if (span <= 0) {
            return false;
        }
        float covered = 0f;
        for (HLine line : lines) {
            if (Math.abs(line.y() - y) <= 3.0f) {
                float overlap = Math.min(x2, line.x2()) - Math.max(x1, line.x1());
                if (overlap > 0) {
                    covered += overlap;
                }
            }
        }
        return covered / span >= 0.65f;
    }

    private static boolean hasVerticalWall(List<VLine> lines, float x, float y1, float y2) {
        float span = y2 - y1;
        if (span <= 0) {
            return false;
        }
        float covered = 0f;
        for (VLine line : lines) {
            if (Math.abs(line.x() - x) <= 3.0f) {
                float overlap = Math.min(y2, line.y2()) - Math.max(y1, line.y1());
                if (overlap > 0) {
                    covered += overlap;
                }
            }
        }
        return covered / span >= 0.65f;
    }

    private static String joinSpansText(List<TextSpan> spans) {
        if (spans.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (TextSpan span : spans) {
            String t = span.text().trim();
            if (!t.isEmpty()) {
                if (!sb.isEmpty()) {
                    sb.append(' ');
                }
                sb.append(t);
            }
        }
        return sb.toString();
    }

    private static TableCell findLeftNeighbor(List<TableCell> cells, TableCell target) {
        TableCell best = null;
        float bestDist = Float.POSITIVE_INFINITY;
        for (TableCell c : cells) {
            if (c == target) {
                continue;
            }
            float yOverlap = Math.min(c.box().y() + c.box().height(), target.box().y() + target.box().height())
                    - Math.max(c.box().y(), target.box().y());
            float gap = target.box().x() - (c.box().x() + c.box().width());
            if (yOverlap >= 6f && gap >= -4f && gap <= 8f) {
                if (gap < bestDist) {
                    bestDist = gap;
                    best = c;
                }
            }
        }
        return best;
    }

    private static TableCell findTopNeighbor(List<TableCell> cells, TableCell target) {
        TableCell best = null;
        float bestDist = Float.POSITIVE_INFINITY;
        for (TableCell c : cells) {
            if (c == target) {
                continue;
            }
            float xOverlap = Math.min(c.box().x() + c.box().width(), target.box().x() + target.box().width())
                    - Math.max(c.box().x(), target.box().x());
            float gap = target.box().y() - (c.box().y() + c.box().height());
            if (xOverlap >= 10f && gap >= -4f && gap <= 8f) {
                if (gap < bestDist) {
                    bestDist = gap;
                    best = c;
                }
            }
        }
        return best;
    }
}
