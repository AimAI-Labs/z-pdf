package io.github.aimailabs.zpdf.composer;

import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.MAX_CONTROLS;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.clamp;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.cleanLabel;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.firstNonBlank;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.round1;
import static io.github.aimailabs.zpdf.composer.TemplatePageGeometry.findNearbyLabel;
import static io.github.aimailabs.zpdf.composer.TemplatePageGeometry.isOccupied;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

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
import io.github.aimailabs.zpdf.composer.TemplatePageGeometry.TextSpan;
import io.github.aimailabs.zpdf.composer.VisualFieldDetector.Check;

final class VisualTemplateStrategy implements TemplateParsingStrategy {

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

            var geometry = TemplatePageGeometry.collectLayout(page, crop);
            List<TextSpan> spans = geometry.spans();
            List<Box> occupied = new ArrayList<>();
            List<ParsedControl> pageControls = new ArrayList<>();

            Box bounds = new Box(0, 0, pageW, pageH);
            Set<TextSpan> consumed = new HashSet<>();
            var checks = VisualFieldDetector.checks(bounds, spans, geometry.checkSquares(), consumed);
            detectCheckAndRadioControls(pageNumber, pageW, pageH, spans, checks, occupied, pageControls, seq);
            List<Box> cells = VisualTableDetector.detect(pageNumber, pageW, pageH, spans, geometry.hLines(),
                    geometry.vLines(), occupied, pageControls, seq);
            for (var field : VisualFieldDetector.fields(bounds, cells, spans, geometry.hLines(), occupied,
                    consumed, false)) {
                Box box = field.box();
                String label = firstNonBlank(field.label(), "填空项 " + (seq[0] + 1));
                pageControls.add(new ParsedControl(
                        "vis-" + pageNumber + "-" + (++seq[0]), field.prefix() + "_" + seq[0], label, field.kind(),
                        pageNumber, round1(box.x()), round1(box.y()), round1(box.width()), round1(box.height()),
                        null, false, false, null, 10.5f, false, TextAlign.LEFT, LabelPosition.NONE, null, null, null,
                        field.kind() == ControlKind.SIGNATURE ? "签章处" : null, null, null, null, null));
            }
            detectHeaderLabels(pageNumber, pageW, spans, occupied, pageControls, seq);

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
            List<Check> candidates, List<Box> occupied, List<ParsedControl> out, int[] seq) {
        boolean[] used = new boolean[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            if (used[i]) {
                continue;
            }
            List<Check> rowGroup = new ArrayList<>();
            rowGroup.add(candidates.get(i));
            used[i] = true;
            for (int j = i + 1; candidates.get(i).radio() && j < candidates.size(); j++) {
                if (used[j] || !candidates.get(j).radio()) {
                    continue;
                }
                Check prev = rowGroup.getLast();
                Check cur = candidates.get(j);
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
                        + Math.max(28f, rowGroup.getLast().caption().length() * 11f);
                float groupW = clamp(lastX - minX, 120f, pageW - minX);
                float groupH = 24f;
                Box groupBox = new Box(minX, Math.max(0f, minY), groupW, Math.min(groupH, pageH - minY));
                if (isOccupied(groupBox, occupied)) {
                    continue;
                }

                String groupLabel = firstNonBlank(findNearbyLabel(spans, groupBox), "单选组");
                if (groupLabel.matches("[\\d.、()（）]+")) {
                    groupLabel = "单选组";
                }
                List<Option> opts = new ArrayList<>();
                for (int k = 0; k < rowGroup.size(); k++) {
                    String txt = firstNonBlank(rowGroup.get(k).caption(), "选项 " + (k + 1));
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
                Check single = rowGroup.getFirst();
                String caption = firstNonBlank(single.caption(), findNearbyLabel(spans, single.box()), "复选框");
                Box marker = single.box();
                float right = Math.min(pageW, marker.right() + 10f + caption.length() * 11f);
                for (Check other : candidates) {
                    if (Math.abs(other.box().y() - marker.y()) <= 6f && other.box().x() > marker.x()) {
                        right = Math.min(right, other.box().x());
                    }
                }
                Box cbBox = new Box(marker.x(), marker.y(), right - marker.x(), marker.height());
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

    private static void detectHeaderLabels(int pageNumber, float pageW, List<TextSpan> spans, List<Box> occupied,
            List<ParsedControl> out, int[] seq) {
        for (TextSpan span : spans) {
            if (span.y() > 140f || span.fontSize() < 14f || span.text().length() < 2 || span.text().length() > 36
                    || span.text().endsWith(":") || span.text().endsWith("：")) {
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
}
