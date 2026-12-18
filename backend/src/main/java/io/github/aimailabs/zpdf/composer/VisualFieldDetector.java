package io.github.aimailabs.zpdf.composer;

import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.MAX_CONTROLS;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.cleanLabel;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.firstNonBlank;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.inferVisualControlKind;
import static io.github.aimailabs.zpdf.composer.TemplatePageGeometry.findNearbyLabel;
import static io.github.aimailabs.zpdf.composer.TemplatePageGeometry.findRightSameLineSpan;
import static io.github.aimailabs.zpdf.composer.TemplatePageGeometry.isOccupied;
import static io.github.aimailabs.zpdf.composer.TemplatePageGeometry.spansInside;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import io.github.aimailabs.zpdf.composer.PdfComposerModels.ControlKind;
import io.github.aimailabs.zpdf.composer.TemplatePageGeometry.Box;
import io.github.aimailabs.zpdf.composer.TemplatePageGeometry.HLine;
import io.github.aimailabs.zpdf.composer.TemplatePageGeometry.TextSpan;

/** 字段模式和表格区块使用相同的版面线索，坐标均为页面左上角起算的 pt。 */
final class VisualFieldDetector {
    static final Pattern CHECK_GLYPH = Pattern.compile("[□☐☑☒○◯]");
    private static final Pattern UNDERLINE = Pattern.compile("[_＿]{3,}");
    private static final Pattern BRACKET = Pattern.compile("[（(][^()（）□☐☑☒○◯_＿]{1,24}[）)]");
    private static final Pattern PART = Pattern.compile(CHECK_GLYPH + "|" + UNDERLINE + "|" + BRACKET
            + "|[\\s\\p{Zs}]{2,}");
    private static final Pattern RECIPIENT = Pattern.compile("[（(][\\p{IsHan} ]{1,16}(?:单位|名称|姓名)[）)]");
    private static final Pattern SEAL = Pattern.compile(".{1,20}[（(]\\s*(?:盖章|公章|章|签章|签字|签名)\\s*[）)]");

    record Check(Box box, String caption, boolean radio, boolean checked) {
    }

    record Field(String prefix, String label, ControlKind kind, Box box) {
    }

    // 先合并被 PDF 写入器分段的文字，再按占位符切开。普通括号（如标题中的版本说明）保留原样。
    static List<TextSpan> splitLines(List<TextSpan> lines, List<HLine> hLines) {
        List<TextSpan> result = new ArrayList<>();
        for (TextSpan line : lines) {
            var matcher = PART.matcher(line.text());
            int start = 0;
            while (matcher.find()) {
                TextSpan part = line.slice(matcher.start(), matcher.end());
                if (BRACKET.matcher(part.text()).matches()
                        && !RECIPIENT.matcher(part.text()).matches()
                        && hLines.stream().noneMatch(h -> onUnderline(part, h))) {
                    continue;
                }
                addText(result, line, start, matcher.start());
                if (!Character.isSpaceChar(part.text().charAt(0)) && !part.text().isBlank()) {
                    result.add(part);
                }
                start = matcher.end();
            }
            addText(result, line, start, line.text().length());
        }
        return result;
    }

    private static void addText(List<TextSpan> out, TextSpan line, int start, int end) {
        while (start < end && Character.isSpaceChar(line.text().charAt(start))) start++;
        while (end > start && Character.isSpaceChar(line.text().charAt(end - 1))) end--;
        if (start < end) {
            out.add(start == 0 && end == line.text().length() ? line : line.slice(start, end));
        }
    }

    static List<Check> checks(Box bounds, List<TextSpan> spans, List<Box> squares, Set<TextSpan> consumed) {
        List<Check> checks = new ArrayList<>();
        List<Box> markers = new ArrayList<>();
        for (TextSpan span : spans) {
            if (checks.size() >= MAX_CONTROLS) {
                break;
            }
            if (!CHECK_GLYPH.matcher(span.text()).matches()) {
                continue;
            }
            consumed.add(span);
            String glyph = span.text();
            // 限制方框自身的宽度，表格中说明文字会作为独立静态文本保留。
            Box box = new Box(span.x(), span.y(), Math.min(17f, span.width()), span.height());
            if (!isOccupied(box, markers)) {
                markers.add(box);
                checks.add(new Check(box, caption(spans, box), "○◯".contains(glyph), "☑☒".contains(glyph)));
            }
        }
        for (Box sq : squares) {
            if (checks.size() >= MAX_CONTROLS) {
                break;
            }
            if (containsCenter(bounds, sq) && !isOccupied(sq, markers)) {
                markers.add(sq);
                checks.add(new Check(sq, caption(spans, sq), false, false));
            }
        }
        checks.sort(Comparator.comparingDouble((Check c) -> c.box().y()).thenComparingDouble(c -> c.box().x()));
        return checks;
    }

    private static String caption(List<TextSpan> spans, Box box) {
        TextSpan right = findRightSameLineSpan(spans, box, 36f);
        if (right == null || CHECK_GLYPH.matcher(right.text()).matches()) {
            return "";
        }
        return cleanLabel(right.text().replaceFirst("[/／、\\s]+$", ""));
    }

    private static boolean containsCenter(Box outer, Box inner) {
        float cx = inner.x() + inner.width() / 2f;
        float cy = inner.y() + inner.height() / 2f;
        return cx >= outer.x() - 2f && cx <= outer.right() + 2f && cy >= outer.y() - 2f && cy <= outer.bottom() + 2f;
    }

    static List<Field> fields(Box bounds, List<Box> cells, List<TextSpan> spans, List<HLine> lines,
            List<Box> occupied, Set<TextSpan> consumed, boolean inBlock) {
        List<Field> fields = new ArrayList<>();
        for (TextSpan span : spans) {
            if (fields.size() >= MAX_CONTROLS) {
                return fields;
            }
            if (UNDERLINE.matcher(span.text()).matches()) {
                String label = firstNonBlank(leftLabel(spans, new HLine(span.box().bottom(), span.x(), span.right())),
                        findNearbyLabel(spans, span.box()));
                add(fields, occupied, "line", label, span.box());
                consumed.add(span);
            }
        }
        for (HLine line : lines) {
            if (fields.size() >= MAX_CONTROLS) {
                return fields;
            }
            float width = line.x2() - line.x1();
            float center = (line.x1() + line.x2()) / 2f;
            if (width < 32f || center < bounds.x() || center > bounds.right()
                    || line.y() <= bounds.y() || line.y() >= bounds.bottom()
                    || !inBlock && (width > bounds.width() * 0.72f || isCellEdge(cells, line))) {
                continue;
            }
            List<TextSpan> above = spansInside(spans, new Box(line.x1() + 4f, line.y() - 15f, width - 8f, 14f));
            if (above.size() == 1 && onUnderline(above.getFirst(), line)) {
                TextSpan hint = above.getFirst();
                String label = hint.text().substring(1, hint.text().length() - 1).strip();
                if (add(fields, occupied, "uline", label, new Box(line.x1(), hint.y(), width, hint.height()))) {
                    consumed.add(hint);
                }
            } else if (above.isEmpty()) {
                String label = leftLabel(spans, line);
                if (inBlock || !label.isEmpty()) {
                    add(fields, occupied, "uline", label, new Box(line.x1(), Math.max(bounds.y(), line.y() - 18f),
                            width, 20f));
                }
            }
        }

        for (TextSpan span : spans) {
            if (fields.size() >= MAX_CONTROLS) {
                return fields;
            }
            if (consumed.contains(span)) {
                continue;
            }
            String raw = span.text().strip();
            if (RECIPIENT.matcher(raw).matches()) {
                if (add(fields, occupied, "hint", raw.substring(1, raw.length() - 1).strip(), span.box())) {
                    consumed.add(span);
                }
                continue;
            }
            boolean seal = SEAL.matcher(raw).matches();
            if (!seal && (!(raw.endsWith(":") || raw.endsWith("：")) || raw.length() > 24)) {
                continue;
            }
            String label = cleanLabel(raw);
            if (label.isEmpty()) {
                continue;
            }
            Box cell = cells.stream().filter(b -> containsCenter(b, span.box())).findFirst().orElse(null);
            addPrompt(fields, occupied, span, spans, cell == null ? bounds : cell, inBlock || cell != null, label, seal);
        }
        return fields;
    }

    private static boolean isCellEdge(List<Box> cells, HLine line) {
        for (Box cell : cells) {
            if ((Math.abs(cell.y() - line.y()) < 2f || Math.abs(cell.bottom() - line.y()) < 2f)
                    && line.x1() <= cell.x() + 2f && line.x2() >= cell.right() - 2f) {
                return true;
            }
        }
        return false;
    }

    private static void addPrompt(List<Field> fields, List<Box> occupied, TextSpan span, List<TextSpan> spans,
            Box region, boolean bounded, String label, boolean seal) {
        float right = region.right() - (bounded ? 4f : 28f);
        float nextY = region.bottom();
        boolean followedByChoices = false;
        for (TextSpan other : spans) {
            if (other == span || other.x() >= region.right() || other.right() <= region.x()) {
                continue;
            }
            if (Math.abs(other.y() - span.y()) <= 6f && other.x() >= span.right() - 2f) {
                right = Math.min(right, other.x() - 4f);
            } else if (other.y() > span.y() + span.height() * 0.7f && other.y() < region.bottom()) {
                nextY = Math.min(nextY, other.y());
                if (other.y() - span.box().bottom() < 12f && CHECK_GLYPH.matcher(other.text()).matches()) {
                    followedByChoices = true;
                }
            }
        }
        // 紧接选项的审查标题不产生额外输入框。意见栏优先使用下方留白。
        if (followedByChoices && label.contains("意见")) {
            return;
        }
        float below = span.box().bottom() + 3f;
        float blank = nextY - below - 3f;
        if (blank >= 28f && right - span.x() >= 40f && (bounded || nextY < region.bottom())
                && inferVisualControlKind(label, 0f) == ControlKind.TEXTAREA) {
            Box area = new Box(span.x(), below, right - span.x(), Math.min(blank, 160f));
            if (add(fields, occupied, "area", label, area)) {
                return;
            }
        }
        float x = span.right() + 4f;
        float width = right - x;
        if (width < (seal ? 24f : 40f)) {
            return;
        }
        if (seal || !bounded) {
            width = Math.min(width, seal ? 76f : 200f);
        }
        float y = Math.max(region.y() + 1f, span.y() - (seal ? 2f : 4f));
        // 下一行的下划线输入框可能比其文字标签更高。
        for (Box other : occupied) {
            if (other.y() > y && other.right() > x && other.x() < x + width) {
                nextY = Math.min(nextY, other.y());
            }
        }
        float height = Math.min(seal ? 28f : 20f, nextY - y - 2f);
        add(fields, occupied, seal ? "seal" : "prompt", label, new Box(x, y, width, height));
    }

    private static boolean add(List<Field> fields, List<Box> occupied, String prefix, String label, Box box) {
        if (box.height() < 8f || box.width() < 8f || isOccupied(box, occupied)) {
            return false;
        }
        occupied.add(box);
        ControlKind kind = "seal".equals(prefix) ? ControlKind.SIGNATURE : inferVisualControlKind(label, box.height());
        fields.add(new Field(prefix, label, kind, box));
        return true;
    }

    private static boolean onUnderline(TextSpan span, HLine line) {
        float dy = line.y() - span.y();
        return dy >= span.height() * 0.6f && dy <= span.height() + 4f
                && line.x1() <= span.x() + 3f && line.x2() >= span.right() - 3f
                && line.x2() - line.x1() <= span.width() * 3f
                && BRACKET.matcher(span.text()).matches();
    }

    private static String leftLabel(List<TextSpan> spans, HLine line) {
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
                if (dy <= 6f && gap >= 0f && gap <= Math.max(36f, cursor.fontSize() * 4f) && gap < minLeftGap
                        && txt.matches("\\p{IsHan}{1,2}")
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
        return combined.replaceAll("(?<=日)[\\s\\p{Zs}]+(?=期)", "");
    }
}
