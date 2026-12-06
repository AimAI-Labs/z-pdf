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
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfPage;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ControlKind;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.LabelPosition;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.Option;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParsedControl;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParsedPage;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.TextAlign;
import io.github.aimailabs.zpdf.composer.TemplatePageGeometry.Box;
import io.github.aimailabs.zpdf.composer.TemplatePageGeometry.HLine;
import io.github.aimailabs.zpdf.composer.TemplatePageGeometry.TextSpan;

final class VisualTemplateStrategy implements TemplateParsingStrategy {
    private static final Pattern UNDERLINE_RUN = Pattern.compile("_{3,}");
    private static final Pattern CHECK_GLYPH = Pattern.compile("[□☐☑☒○◯]");

    @Override
    public Result parse(PdfDocument document, List<ParsedPage> pages) {
        List<ParsedControl> all = new ArrayList<>();
        int[] seq = { 0 };

        for (int pageNumber = 1; pageNumber <= document.getNumberOfPages(); pageNumber++) {
            if (all.size() >= MAX_CONTROLS) {
                break;
            }
            PdfPage page = document.getPage(pageNumber);
            Rectangle crop = page.getCropBox();
            float pageW = crop.getWidth();
            float pageH = crop.getHeight();

            var geometry = TemplatePageGeometry.collect(page, crop);
            List<TextSpan> spans = geometry.spans();
            List<Box> occupied = new ArrayList<>();
            List<ParsedControl> pageControls = new ArrayList<>();

            // 1. 识别复选框/单选组（矢量小方框或 □/☐ 字符）
            detectCheckAndRadioControls(pageNumber, pageW, pageH, spans, geometry.checkSquares(), occupied, pageControls,
                    seq);

            // 2. 识别矢量表格单元格（空白填写格 + 邻格/格内标签）
            VisualTableDetector.detect(pageNumber, pageW, pageH, spans, geometry.hLines(), geometry.vLines(), occupied,
                    pageControls, seq);

            // 3. 识别下划线填空项
            detectUnderlineFields(pageNumber, pageW, pageH, spans, geometry.hLines(), occupied, pageControls, seq);

            // 4. 识别页面顶部居中大标题
            detectHeaderLabels(pageNumber, pageW, spans, occupied, pageControls, seq);

            // 5. 若仍未提取出任何交互控件，兜底识别 "标签：" 右侧大留白
            boolean hasInteractive = pageControls.stream()
                    .anyMatch(c -> c.kind() != ControlKind.LABEL && c.kind() != ControlKind.DIVIDER);
            if (!hasInteractive) {
                detectColonPromptFields(pageNumber, pageW, pageH, spans, occupied, pageControls, seq);
            }

            // 按从上到下、从左到右排序
            pageControls.sort(Comparator.comparingDouble(ParsedControl::y).thenComparingDouble(ParsedControl::x));
            for (ParsedControl c : pageControls) {
                if (all.size() >= MAX_CONTROLS) {
                    break;
                }
                all.add(c);
            }
        }
        return new Result(pages, all);
    }

    private static void detectCheckAndRadioControls(int pageNumber, float pageW, float pageH, List<TextSpan> spans,
            List<Box> checkSquares, List<Box> occupied, List<ParsedControl> out, int[] seq) {
        List<CheckCandidate> candidates = new ArrayList<>();

        for (Box sq : checkSquares) {
            if (isOccupied(sq, occupied)) {
                continue;
            }
            TextSpan right = findRightSameLineSpan(spans, sq, 120f);
            String optText = right == null ? "" : cleanLabel(right.text());
            candidates.add(new CheckCandidate(sq, optText, false));
        }

        for (TextSpan span : spans) {
            Matcher m = CHECK_GLYPH.matcher(span.text());
            if (!m.find()) {
                continue;
            }
            String rest = cleanLabel(CHECK_GLYPH.matcher(span.text()).replaceAll(""));
            if (rest.isEmpty()) {
                TextSpan right = findRightSameLineSpan(spans, span.box(), 100f);
                rest = right == null ? "" : cleanLabel(right.text());
            }
            Box box = new Box(span.x(), span.y(), Math.min(14f, Math.max(10f, span.height())),
                    Math.min(14f, Math.max(10f, span.height())));
            if (!isOccupied(box, occupied)) {
                boolean checked = span.text().contains("☑") || span.text().contains("☒");
                candidates.add(new CheckCandidate(box, rest, checked));
            }
        }

        if (candidates.isEmpty()) {
            return;
        }
        candidates.sort(Comparator.comparingDouble((CheckCandidate c) -> c.box().y())
                .thenComparingDouble(c -> c.box().x()));

        boolean[] used = new boolean[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            if (used[i]) {
                continue;
            }
            List<CheckCandidate> rowGroup = new ArrayList<>();
            rowGroup.add(candidates.get(i));
            used[i] = true;
            for (int j = i + 1; j < candidates.size(); j++) {
                if (used[j]) {
                    continue;
                }
                CheckCandidate prev = rowGroup.getLast();
                CheckCandidate cur = candidates.get(j);
                if (Math.abs(cur.box().y() - prev.box().y()) <= 8f
                        && cur.box().x() - prev.box().x() <= 160f) {
                    rowGroup.add(cur);
                    used[j] = true;
                }
            }

            if (rowGroup.size() >= 2) {
                float minX = rowGroup.getFirst().box().x();
                float minY = rowGroup.getFirst().box().y() - 3f;
                float lastX = rowGroup.getLast().box().x() + rowGroup.getLast().box().width()
                        + Math.max(28f, rowGroup.getLast().optionText().length() * 11f);
                float groupW = clamp(lastX - minX, 120f, pageW - minX);
                float groupH = 24f;
                Box groupBox = new Box(minX, Math.max(0f, minY), groupW, Math.min(groupH, pageH - minY));
                if (isOccupied(groupBox, occupied)) {
                    continue;
                }

                String groupLabel = firstNonBlank(findNearbyLabel(spans, groupBox), "单选组");
                List<Option> opts = new ArrayList<>();
                for (int k = 0; k < rowGroup.size(); k++) {
                    String txt = firstNonBlank(rowGroup.get(k).optionText(), "选项 " + (k + 1));
                    opts.add(new Option("opt_" + (k + 1), txt));
                }
                occupied.add(groupBox);
                out.add(new ParsedControl(
                        "vis-" + pageNumber + "-" + (++seq[0]),
                        "radio_" + seq[0],
                        groupLabel,
                        ControlKind.RADIO,
                        pageNumber,
                        round1(groupBox.x()),
                        round1(groupBox.y()),
                        round1(groupBox.width()),
                        round1(groupBox.height()),
                        null,
                        false,
                        false,
                        null,
                        10f,
                        false,
                        TextAlign.LEFT,
                        LabelPosition.NONE,
                        null,
                        opts,
                        "horizontal",
                        null,
                        null,
                        null,
                        null,
                        null));
            } else {
                CheckCandidate single = rowGroup.getFirst();
                String caption = firstNonBlank(single.optionText(), findNearbyLabel(spans, single.box()), "复选框");
                float w = clamp(single.box().width() + 10f + caption.length() * 11f, 60f, pageW - single.box().x());
                Box cbBox = new Box(single.box().x(), Math.max(0f, single.box().y() - 3f), w, 22f);
                if (isOccupied(cbBox, occupied)) {
                    continue;
                }
                occupied.add(cbBox);
                out.add(new ParsedControl(
                        "vis-" + pageNumber + "-" + (++seq[0]),
                        "checkbox_" + seq[0],
                        caption,
                        ControlKind.CHECKBOX,
                        pageNumber,
                        round1(cbBox.x()),
                        round1(cbBox.y()),
                        round1(cbBox.width()),
                        round1(cbBox.height()),
                        single.checked(),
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
                        caption,
                        null,
                        null,
                        null,
                        null));
            }
        }
    }

    private static void detectUnderlineFields(int pageNumber, float pageW, float pageH, List<TextSpan> spans,
            List<HLine> hLines, List<Box> occupied, List<ParsedControl> out, int[] seq) {
        // 1. 文本内的下划线占位符（例如：姓名：__________）
        for (TextSpan span : spans) {
            Matcher m = UNDERLINE_RUN.matcher(span.text());
            if (!m.find()) {
                continue;
            }
            String prefix = cleanLabel(span.text().substring(0, m.start()));
            float ratioStart = (float) m.start() / Math.max(1, span.text().length());
            float ratioEnd = (float) m.end() / Math.max(1, span.text().length());
            float fieldX = span.x() + span.width() * ratioStart;
            float fieldW = Math.max(60f, span.width() * (ratioEnd - ratioStart));
            Box box = new Box(Math.max(0f, prefix.isEmpty() ? fieldX : span.x()), Math.max(0f, span.y() - 3f),
                    Math.min(pageW - span.x(), prefix.isEmpty() ? fieldW : (span.x() + span.width() - span.x())),
                    24f);
            if (isOccupied(box, occupied)) {
                continue;
            }
            String label = firstNonBlank(prefix, findNearbyLabel(spans, box), "填空项 " + (seq[0] + 1));
            ControlKind kind = inferVisualControlKind(label, 24f);
            occupied.add(box);
            out.add(new ParsedControl(
                    "vis-" + pageNumber + "-" + (++seq[0]),
                    "line_" + seq[0],
                    label,
                    kind,
                    pageNumber,
                    round1(box.x()),
                    round1(box.y()),
                    round1(box.width()),
                    24f,
                    null,
                    false,
                    false,
                    null,
                    10.5f,
                    false,
                    TextAlign.LEFT,
                    prefix.isEmpty() ? LabelPosition.NONE : LabelPosition.LEFT,
                    prefix.isEmpty() ? null : Math.min(90f, Math.max(36f, round1(fieldX - span.x()))),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null));
        }

        // 2. 独立水平下划线（非表格长横线，且右侧紧贴标签文本）
        for (HLine line : hLines) {
            float len = line.x2() - line.x1();
            if (len < 40f || len > pageW * 0.72f) {
                continue;
            }
            Box lineBox = new Box(line.x1(), Math.max(0f, line.y() - 20f), len, 22f);
            if (isOccupied(lineBox, occupied)) {
                continue;
            }
            // 仅当线段上方区域无文字覆盖时才视为填空下划线
            if (!spansInside(spans, new Box(line.x1() + 4f, line.y() - 16f, len - 8f, 14f)).isEmpty()) {
                continue;
            }
            String label = findLeftLabelForLine(spans, line);
            if (label.isEmpty()) {
                continue;
            }
            ControlKind kind = inferVisualControlKind(label, 22f);
            occupied.add(lineBox);
            out.add(new ParsedControl(
                    "vis-" + pageNumber + "-" + (++seq[0]),
                    "uline_" + seq[0],
                    label,
                    kind,
                    pageNumber,
                    round1(lineBox.x()),
                    round1(lineBox.y()),
                    round1(lineBox.width()),
                    22f,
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

    private static void detectHeaderLabels(int pageNumber, float pageW, List<TextSpan> spans, List<Box> occupied,
            List<ParsedControl> out, int[] seq) {
        for (TextSpan span : spans) {
            if (span.y() > 140f || span.fontSize() < 14f || span.text().length() < 2 || span.text().length() > 36) {
                continue;
            }
            Box box = span.box();
            if (isOccupied(box, occupied)) {
                continue;
            }
            boolean centered = Math.abs((span.x() + span.width() / 2f) - pageW / 2f) < pageW * 0.16f;
            if (!centered && span.fontSize() < 16f) {
                continue;
            }
            occupied.add(box);
            out.add(new ParsedControl(
                    "vis-" + pageNumber + "-" + (++seq[0]),
                    "title_" + seq[0],
                    cleanLabel(span.text()),
                    ControlKind.LABEL,
                    pageNumber,
                    round1(span.x()),
                    round1(span.y()),
                    round1(Math.max(span.width() + 8f, 120f)),
                    round1(Math.max(span.height() + 4f, 24f)),
                    span.text().trim(),
                    false,
                    true,
                    null,
                    clamp(round1(span.fontSize()), 6f, 48f),
                    span.bold() || span.fontSize() >= 14f,
                    centered ? TextAlign.CENTER : TextAlign.LEFT,
                    LabelPosition.NONE,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null));
        }
    }

    private static void detectColonPromptFields(int pageNumber, float pageW, float pageH, List<TextSpan> spans,
            List<Box> occupied, List<ParsedControl> out, int[] seq) {
        for (TextSpan span : spans) {
            String raw = span.text().trim();
            if (!(raw.endsWith(":") || raw.endsWith("：")) || raw.length() > 24) {
                continue;
            }
            String label = cleanLabel(raw);
            if (label.isEmpty()) {
                continue;
            }
            float startX = span.right() + 6f;
            float maxRight = pageW - 28f;
            for (TextSpan other : spans) {
                if (other == span) {
                    continue;
                }
                if (Math.abs(other.y() - span.y()) <= 8f && other.x() > span.right()) {
                    maxRight = Math.min(maxRight, other.x() - 10f);
                }
            }
            float availW = maxRight - startX;
            if (availW < 45f) {
                continue;
            }
            float w = clamp(Math.min(availW, 200f), 45f, pageW - startX);
            Box box = new Box(startX, Math.max(0f, span.y() - 2f), w, 24f);
            if (box.y() + box.height() > pageH || isOccupied(box, occupied)) {
                continue;
            }
            ControlKind kind = inferVisualControlKind(label, 24f);
            occupied.add(box);
            out.add(new ParsedControl(
                    "vis-" + pageNumber + "-" + (++seq[0]),
                    "prompt_" + seq[0],
                    label,
                    kind,
                    pageNumber,
                    round1(box.x()),
                    round1(box.y()),
                    round1(box.width()),
                    round1(box.height()),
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

    private record CheckCandidate(Box box, String optionText, boolean checked) {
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

    private static String findLeftLabelForLine(List<TextSpan> spans, HLine line) {
        String best = "";
        float bestGap = Float.POSITIVE_INFINITY;
        for (TextSpan span : spans) {
            float dy = Math.abs((span.y() + span.height() * 0.8f) - line.y());
            float gap = line.x1() - span.right();
            if (dy <= 10f && gap >= -4f && gap <= 32f && gap < bestGap) {
                String candidate = cleanLabel(span.text());
                if (!candidate.isEmpty() && candidate.length() <= 24) {
                    bestGap = gap;
                    best = candidate;
                }
            }
        }
        return best;
    }
}
