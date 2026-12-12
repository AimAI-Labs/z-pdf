package io.github.aimailabs.zpdf.pdf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.itextpdf.io.font.PdfEncodings;
import com.itextpdf.io.font.constants.StandardFonts;
import com.itextpdf.kernel.colors.ColorConstants;
import com.itextpdf.kernel.colors.DeviceRgb;
import com.itextpdf.kernel.font.PdfFont;
import com.itextpdf.kernel.font.PdfFontFactory;
import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfObject;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.PdfResources;
import com.itextpdf.kernel.pdf.PdfStream;
import com.itextpdf.kernel.pdf.PdfString;
import com.itextpdf.kernel.pdf.canvas.PdfCanvas;
import io.github.aimailabs.zpdf.error.ApiProblem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 页面文本编辑：删除原有文本绘制指令（必要时回退为矩形覆盖），并在目标基线位置重绘新文本。
 *
 * <p>擦除优先走内容流指令级改写：只让命中区域的 Tj/TJ 失效，页面其余矢量与图像保持不变。
 * 当内容流含内联图像或目标文本位于 Form XObject 内部而无法定位时，对该文本块回退为填充覆盖。
 * 新文本优先复用原字体（保持字形一致），原字体缺少所需字形时回退到配置的统一字体。
 */
@Component
public class PdfTextEditor {
    private static final Logger log = LoggerFactory.getLogger(PdfTextEditor.class);
    private static final int MAX_CHANGES = 200;
    private static final int MAX_RECTS_PER_CHANGE = 64;
    private static final int MAX_TEXT = 2000;
    private static final float HIT_EPSILON = 2.5f;
    private static final float DEFAULT_FONT_SIZE = 12f;
    private static final float MAX_FONT_SIZE = 500f;
    private static final Set<PdfName> SKIPPED_STREAM_KEYS = Set.of(
            PdfName.Length,
            PdfName.Filter,
            PdfName.DecodeParms,
            new PdfName("DL"),
            PdfName.F,
            PdfName.FFilter,
            new PdfName("FDecodeParms"));

    private final PdfInspection inspection;
    private final String fontPath;

    public PdfTextEditor(PdfInspection inspection, @Value("${APP_PDF_FONT_PATH:${app.pdf.font-path:}}") String fontPath) {
        this.inspection = inspection;
        this.fontPath = fontPath;
    }

    /** 文本块矩形（PDF 用户空间，左下与右上两点）。 */
    public record Rect(float x1, float y1, float x2, float y2) {
        boolean containsBaseline(float y) {
            return y >= Math.min(y1, y2) - HIT_EPSILON && y <= Math.max(y1, y2) + HIT_EPSILON;
        }

        float width() {
            return Math.abs(x2 - x1);
        }

        float height() {
            return Math.abs(y2 - y1);
        }
    }

    /** 单条文本编辑：命中矩形组（为空且非删除表示自由新增文本）、新文本、目标基线起点、字号、可选 RGB 颜色与旋转角度。 */
    public record Change(int pageIndex, List<Rect> rects, String text, float x, float y, Float fontSize,
            boolean removed, String original, float[] color, Float rotation) {
        public Change(int pageIndex, List<Rect> rects, String text, float x, float y, Float fontSize, boolean removed) {
            this(pageIndex, rects, text, x, y, fontSize, removed, null, null, null);
        }

        public Change(int pageIndex, List<Rect> rects, String text, float x, float y, Float fontSize, boolean removed,
                String original) {
            this(pageIndex, rects, text, x, y, fontSize, removed, original, null, null);
        }
    }

    public record Outcome(int pageCount, int erased, int covered, int added, int drawn, boolean coverFallback,
            boolean fontFallback) {
    }

    public Outcome apply(Path input, OutputStream output, List<Change> changes) throws IOException {
        List<Change> validated = validate(changes);
        var stats = new Stats();
        // 字体对象绑定在具体的 PdfDocument 上，绝不能在请求之间共享，因此每次调用都新建作用域。
        var fonts = new FontScope();
        inspection.edit(input, output, document -> {
            int pageCount = document.getNumberOfPages();
            for (Change change : validated) {
                if (change.pageIndex() < 0 || change.pageIndex() >= pageCount) {
                    throw ApiProblem.badRequest("Text edit references a page outside the document.");
                }
            }
            Map<Integer, List<IndexedChange>> byPage = new LinkedHashMap<>();
            for (int index = 0; index < validated.size(); index++) {
                Change change = validated.get(index);
                byPage.computeIfAbsent(change.pageIndex(), key -> new ArrayList<>())
                        .add(new IndexedChange(index, change));
            }
            for (var entry : byPage.entrySet()) {
                processPage(document, document.getPage(entry.getKey() + 1), entry.getValue(), stats, fonts);
            }
            stats.pageCount = pageCount;
        });
        log.debug("pdf_text_edit action=APPLY changes={} erased={} covered={} added={} drawn={} coverFallback={} "
                + "fontFallback={}", validated.size(), stats.erased, stats.covered, stats.added, stats.drawn,
                stats.coverFallback, stats.fontFallback);
        return new Outcome(stats.pageCount, stats.erased, stats.covered, stats.added, stats.drawn,
                stats.coverFallback, stats.fontFallback);
    }

    private void processPage(PdfDocument document, PdfPage page, List<IndexedChange> changes, Stats stats,
            FontScope fonts) {
        byte[] raw = page.getContentBytes();
        byte[] erased = raw;
        PdfPageTextScanner.Scan scan = PdfPageTextScanner.scan(page, raw);
        List<PdfPageTextScanner.TextCommand> commands = scan.commands();
        boolean[] claimed = new boolean[commands.size()];
        List<PdfPageTextScanner.Replacement> pageReplacements = new ArrayList<>();
        Map<PdfPageTextScanner.FormTarget, List<PdfPageTextScanner.Replacement>> formReplacements = new LinkedHashMap<>();
        List<Change> coverRegions = new ArrayList<>();
        List<Draw> draws = new ArrayList<>();
        int firstReplacementEditIndex = -1;

        for (IndexedChange indexed : changes) {
            Change change = indexed.change();
            if (!change.removed() && (change.rects() == null || change.rects().isEmpty())) {
                stats.added++;
                draws.add(new Draw(change, null));
                continue;
            }
            var matches = matchBlock(commands, claimed, change, indexed.editIndex());
            if (!matches.isEmpty()) {
                var command = commands.get(matches.getFirst());
                if (firstReplacementEditIndex < 0) {
                    firstReplacementEditIndex = indexed.editIndex();
                }
                for (int hit : matches) {
                    claimed[hit] = true;
                    var hitCmd = commands.get(hit);
                    if (hitCmd.formTarget() == null) {
                        pageReplacements.addAll(hitCmd.replacements());
                    } else {
                        formReplacements.computeIfAbsent(hitCmd.formTarget(), key -> new ArrayList<>())
                                .addAll(hitCmd.replacements());
                    }
                }
                stats.erased++;
                if (!change.removed()) {
                    draws.add(new Draw(change, command));
                }
                continue;
            }
            // 无法定位原始绘制指令：原位置必须不可见，否则新旧文字会重叠。
            coverRegions.add(change);
            stats.covered++;
            stats.coverFallback = true;
            if (!change.removed()) {
                draws.add(new Draw(change, null));
            }
        }

        if (!pageReplacements.isEmpty() && scan.supported()) {
            byte[] rewritten = rewrite(raw, pageReplacements);
            if (rewritten == null) {
                throw ambiguousText(Math.max(0, firstReplacementEditIndex), changes.getFirst().change().pageIndex());
            }
            erased = rewritten;
        }

        PdfDictionary updatedPageResources = null;
        if (!formReplacements.isEmpty() && scan.supported()) {
            updatedPageResources = applyFormReplacements(
                    document,
                    page,
                    formReplacements,
                    Math.max(0, firstReplacementEditIndex),
                    changes.getFirst().change().pageIndex());
        }

        boolean needDraw = !coverRegions.isEmpty() || !draws.isEmpty();
        if (erased == raw && !needDraw) {
            return;
        }
        PdfStream drawStream = null;
        if (needDraw) {
            PdfResources resources = updatedPageResources != null
                    ? new PdfResources(updatedPageResources)
                    : page.getResources();
            if (resources == null) {
                throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_READ_ONLY",
                        "The page has no resource dictionary to draw on.");
            }
            // 追加绘制流：白底覆盖与重绘文字都写在新内容流末尾，保证位于原有内容之上。
            drawStream = new PdfStream();
            drawStream.makeIndirect(document);
            var canvas = new PdfCanvas(drawStream, resources, document);
            if (!coverRegions.isEmpty()) {
                canvas.saveState();
                canvas.setFillColor(ColorConstants.WHITE);
                for (Change change : coverRegions) {
                    for (Rect rect : change.rects()) {
                        float left = Math.min(rect.x1(), rect.x2());
                        float bottom = Math.min(rect.y1(), rect.y2());
                        canvas.rectangle(left, bottom, rect.width(), rect.height()).fill();
                    }
                }
                canvas.restoreState();
            }
            for (Draw draw : draws) {
                drawText(canvas, resources, draw, stats, fonts);
            }
            drawStream.setModified();
        }

        replaceContents(document, page, erased, drawStream);
    }

    private record XObjectUpdate(String name, PdfStream stream) {
    }

    /**
     * 按从深到浅顺序克隆并重写命中文本的 Form XObject，同时浅拷贝沿途的 Resources/XObject 字典，
     * 避免直接修改可能被文档其他页面共享的 XObject 流或资源字典。
     */
    private static PdfDictionary applyFormReplacements(
            PdfDocument document,
            PdfPage page,
            Map<PdfPageTextScanner.FormTarget, List<PdfPageTextScanner.Replacement>> formReplacements,
            int fallbackEditIndex,
            int pageIndex) {
        var allTargets = new LinkedHashMap<PdfPageTextScanner.FormTarget, Boolean>();
        for (PdfPageTextScanner.FormTarget target : formReplacements.keySet()) {
            for (PdfPageTextScanner.FormTarget cur = target; cur != null; cur = cur.parent()) {
                allTargets.putIfAbsent(cur, Boolean.TRUE);
            }
        }
        List<PdfPageTextScanner.FormTarget> ordered = new ArrayList<>(allTargets.keySet());
        ordered.sort(Comparator.comparingInt(PdfPageTextScanner.FormTarget::depth).reversed());

        Map<PdfPageTextScanner.FormTarget, PdfStream> clonedByTarget = new LinkedHashMap<>();
        Map<PdfPageTextScanner.FormTarget, List<XObjectUpdate>> childUpdates = new LinkedHashMap<>();
        List<XObjectUpdate> pageUpdates = new ArrayList<>();

        for (PdfPageTextScanner.FormTarget target : ordered) {
            List<PdfPageTextScanner.Replacement> replacements = formReplacements.get(target);
            byte[] nextBytes = target.rawBytes();
            if (replacements != null && !replacements.isEmpty()) {
                nextBytes = rewrite(target.rawBytes(), replacements);
                if (nextBytes == null) {
                    throw ambiguousText(fallbackEditIndex, pageIndex);
                }
            }
            PdfStream cloned = new PdfStream(nextBytes);
            PdfDictionary sourceDict = target.stream();
            for (PdfName key : sourceDict.keySet()) {
                if (SKIPPED_STREAM_KEYS.contains(key)) {
                    continue;
                }
                PdfObject value = sourceDict.get(key, false);
                if (value != null) {
                    cloned.put(key, value);
                }
            }
            List<XObjectUpdate> nested = childUpdates.get(target);
            if (nested != null && !nested.isEmpty()) {
                PdfDictionary baseResources = inheritedResourcesDict(target, page);
                replaceXObjects(cloned, baseResources, nested);
            }
            cloned.makeIndirect(document);
            cloned.setModified();
            clonedByTarget.put(target, cloned);

            var update = new XObjectUpdate(target.xobjectName(), cloned);
            if (target.parent() == null) {
                pageUpdates.add(update);
            } else {
                childUpdates.computeIfAbsent(target.parent(), k -> new ArrayList<>()).add(update);
            }
        }

        if (pageUpdates.isEmpty()) {
            return null;
        }
        PdfDictionary pageBaseRes = page.getPdfObject().getAsDictionary(PdfName.Resources);
        return replaceXObjects(page.getPdfObject(), pageBaseRes, pageUpdates);
    }

    private static PdfDictionary inheritedResourcesDict(PdfPageTextScanner.FormTarget target, PdfPage page) {
        for (PdfPageTextScanner.FormTarget cur = target; cur != null; cur = cur.parent()) {
            PdfDictionary res = cur.stream().getAsDictionary(PdfName.Resources);
            if (res != null) {
                return res;
            }
        }
        return page.getPdfObject().getAsDictionary(PdfName.Resources);
    }

    private static PdfDictionary replaceXObjects(
            PdfDictionary ownerDict,
            PdfDictionary baseResources,
            List<XObjectUpdate> updates) {
        PdfDictionary newRes = baseResources != null ? shallowCopyDict(baseResources) : new PdfDictionary();
        PdfDictionary oldXObj = baseResources != null ? baseResources.getAsDictionary(PdfName.XObject) : null;
        PdfDictionary newXObj = oldXObj != null ? shallowCopyDict(oldXObj) : new PdfDictionary();
        for (XObjectUpdate update : updates) {
            newXObj.put(new PdfName(update.name()), update.stream().getIndirectReference());
        }
        newRes.put(PdfName.XObject, newXObj);
        ownerDict.put(PdfName.Resources, newRes);
        ownerDict.setModified();
        return newRes;
    }

    private static PdfDictionary shallowCopyDict(PdfDictionary source) {
        PdfDictionary copy = new PdfDictionary();
        for (PdfName key : source.keySet()) {
            PdfObject value = source.get(key, false);
            if (value != null) {
                copy.put(key, value);
            }
        }
        return copy;
    }

    /**
     * 用重写后的基础内容流 + 绘制流替换页面 Contents。
     *
     * <p>追加模式下直接改写原内容流对象不会被写入新版本，必须新建间接对象并标记页面字典已修改。
     */
    private static void replaceContents(PdfDocument document, PdfPage page, byte[] erased, PdfStream drawStream) {
        PdfStream base = new PdfStream(erased);
        base.makeIndirect(document);
        base.setModified();
        var contents = new PdfArray();
        contents.add(base.getIndirectReference());
        if (drawStream != null) {
            contents.add(drawStream.getIndirectReference());
        }
        page.getPdfObject().put(PdfName.Contents, contents);
        page.getPdfObject().setModified();
    }

    private void drawText(PdfCanvas canvas, PdfResources resources, Draw draw, Stats stats, FontScope fonts) {
        String text = draw.change.text();
        if (text == null || text.isEmpty()) {
            return;
        }
        String normalizedText = text.replace("\r\n", "\n").replace('\r', '\n');
        float size = draw.fontSize();
        if (size <= 0) {
            size = DEFAULT_FONT_SIZE;
        }
        PdfFont font = resolveOriginalFont(fonts, resources, draw.command);
        if (font == null || !canReuseFont(font, normalizedText)) {
            font = fallbackFont(fonts, normalizedText, stats);
        }
        if (font == null || !supports(font, normalizedText)) {
            throw new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "FONT_MISSING_GLYPH",
                    "The edited text contains characters no available PDF font can render.");
        }
        float[] color = draw.change.color() != null && draw.change.color().length == 3
                ? draw.change.color()
                : (draw.command == null || draw.command.fillColor() == null
                        ? new float[] { 0, 0, 0 }
                        : draw.command.fillColor());
        float angle = draw.change.rotation() != null
                ? draw.change.rotation()
                : (draw.command == null ? 0f : draw.command.rotation());
        double rad = Math.toRadians(angle);
        float cos = Math.abs(angle) < 0.05f ? 1f : (float) Math.cos(rad);
        float sin = Math.abs(angle) < 0.05f ? 0f : (float) Math.sin(rad);
        String[] lines = normalizedText.split("\n", -1);
        float lineHeight = size * 1.25f;
        canvas.saveState();
        canvas.setFillColor(new DeviceRgb(clamp(color[0]), clamp(color[1]), clamp(color[2])));
        canvas.beginText();
        canvas.setFontAndSize(font, size);
        for (int lineIndex = 0; lineIndex < lines.length; lineIndex++) {
            String line = lines[lineIndex];
            if (line.isEmpty()) {
                continue;
            }
            float lineX = draw.change.x() + sin * lineIndex * lineHeight;
            float lineY = draw.change.y() - cos * lineIndex * lineHeight;
            canvas.setTextMatrix(cos, sin, -sin, cos, lineX, lineY);
            canvas.showText(line);
        }
        canvas.endText();
        canvas.restoreState();
        stats.drawn++;
    }

    private static List<Integer> matchBlock(List<PdfPageTextScanner.TextCommand> commands, boolean[] claimed,
            Change change, int editIndex) {
        var hits = new ArrayList<Integer>();
        boolean[] covered = new boolean[change.rects().size()];
        float blockLeft = change.rects().stream().map(rect -> Math.min(rect.x1(), rect.x2()))
                .min(Float::compare).orElseThrow();
        float right = change.rects().stream().map(rect -> Math.max(rect.x1(), rect.x2())).max(Float::compare).orElseThrow();
        float blockBottom = change.rects().stream().map(rect -> Math.min(rect.y1(), rect.y2()))
                .min(Float::compare).orElseThrow();
        float blockTop = change.rects().stream().map(rect -> Math.max(rect.y1(), rect.y2()))
                .max(Float::compare).orElseThrow();
        for (int index = 0; index < commands.size(); index++) {
            var command = commands.get(index);
            boolean rotated = Math.abs(command.rotation()) >= 0.5f;
            float cmdMinX = Math.min(command.x(), command.endX());
            float cmdMaxX = Math.max(command.x(), command.endX());
            float cmdMinY = Math.min(command.y(), command.endY());
            float cmdMaxY = Math.max(command.y(), command.endY());
            boolean intersects = false;
            for (int i = 0; i < covered.length; i++) {
                Rect rect = change.rects().get(i);
                float left = Math.min(rect.x1(), rect.x2());
                float end = Math.max(rect.x1(), rect.x2());
                float bottom = Math.min(rect.y1(), rect.y2());
                float top = Math.max(rect.y1(), rect.y2());
                if (rotated) {
                    if (cmdMaxX < left - 0.1f || cmdMinX > end + 0.1f
                            || cmdMaxY < bottom - HIT_EPSILON || cmdMinY > top + HIT_EPSILON) {
                        continue;
                    }
                    if (claimed[index] || cmdMinX < blockLeft - HIT_EPSILON || cmdMaxX > right + HIT_EPSILON
                            || cmdMinY < blockBottom - HIT_EPSILON || cmdMaxY > blockTop + HIT_EPSILON) {
                        throw ambiguousText(editIndex, change.pageIndex());
                    }
                } else {
                    if (command.x() >= end - 0.1f || command.endX() <= left + 0.1f
                            || !rect.containsBaseline(command.y())) {
                        continue;
                    }
                    if (claimed[index] || command.x() < blockLeft - HIT_EPSILON || command.endX() > right + HIT_EPSILON) {
                        throw ambiguousText(editIndex, change.pageIndex());
                    }
                }
                intersects = true;
                covered[i] = true;
            }
            if (intersects) hits.add(index);
        }
        if (hits.isEmpty()) return hits;
        for (boolean matched : covered) {
            if (!matched) throw ambiguousText(editIndex, change.pageIndex());
        }
        float refAngle = commands.get(hits.getFirst()).rotation();
        double rad = Math.toRadians(refAngle);
        float cos = (float) Math.cos(rad);
        float sin = (float) Math.sin(rad);
        hits.sort(Comparator.comparingDouble(i -> {
            var cmd = commands.get(i);
            return cmd.x() * cos + cmd.y() * sin;
        }));
        var original = new StringBuilder();
        float previousEnd = Float.NEGATIVE_INFINITY;
        PdfPageTextScanner.TextCommand lastAppended = null;
        for (int hit : hits) {
            var command = commands.get(hit);
            if (lastAppended != null
                    && command.text().equals(lastAppended.text())
                    && Math.hypot(command.x() - lastAppended.x(), command.y() - lastAppended.y())
                            <= Math.max(1.5f, command.fontSize() * 0.2f)) {
                // 伪加粗（同位置微偏移重绘相同文本）：一并擦除但避免误判为重叠冲突。
                continue;
            }
            float projStart = command.x() * cos + command.y() * sin;
            float projEnd = command.endX() * cos + command.endY() * sin;
            if (projStart < previousEnd - HIT_EPSILON) throw ambiguousText(editIndex, change.pageIndex());
            original.append(command.text());
            previousEnd = Math.max(projStart, projEnd);
            lastAppended = command;
        }
        String scanned = original.toString();
        if (change.original() != null && scanned.indexOf('\uFFFD') < 0
                && !normalized(scanned).equals(normalized(change.original()))) {
            throw ambiguousText(editIndex, change.pageIndex());
        }
        return hits;
    }

    private static String normalized(String text) {
        return java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC).replaceAll("(?U)\\s+", "");
    }

    private static ApiProblem ambiguousText(int editIndex, int pageIndex) {
        return new ApiProblem(HttpStatus.CONFLICT, "AMBIGUOUS_TEXT_BLOCK",
                "Cannot match the full source text without changing nearby text.")
                .with("editIndex", editIndex)
                .with("pageIndex", pageIndex);
    }

    /** 按字节区间把命中指令替换为等义空操作，保留其余内容原样。 */
    private static byte[] rewrite(byte[] raw, List<PdfPageTextScanner.Replacement> replacements) {
        List<PdfPageTextScanner.Replacement> ordered = new ArrayList<>(replacements);
        ordered.sort(Comparator.comparingInt(PdfPageTextScanner.Replacement::start));
        var out = new ByteArrayOutputStream(raw.length);
        int cursor = 0;
        for (PdfPageTextScanner.Replacement replacement : ordered) {
            if (replacement.start() < cursor || replacement.start() < 0 || replacement.end() > raw.length
                    || replacement.end() < replacement.start()) {
                return null;
            }
            out.write(raw, cursor, replacement.start() - cursor);
            out.write(replacement.bytes(), 0, replacement.bytes().length);
            cursor = replacement.end();
        }
        out.write(raw, cursor, raw.length - cursor);
        return out.toByteArray();
    }


    private PdfFont resolveOriginalFont(FontScope fonts, PdfResources pageResources,
            PdfPageTextScanner.TextCommand command) {
        if (command == null || command.fontName() == null) {
            return null;
        }
        for (PdfPageTextScanner.FormTarget cur = command.formTarget(); cur != null; cur = cur.parent()) {
            PdfDictionary resDict = cur.stream().getAsDictionary(PdfName.Resources);
            if (resDict != null) {
                PdfFont found = fontFor(fonts, new PdfResources(resDict), command.fontName());
                if (found != null) {
                    return found;
                }
            }
        }
        return fontFor(fonts, pageResources, command.fontName());
    }

    private PdfFont fontFor(FontScope fonts, PdfResources resources, String name) {
        if (name == null || resources == null) {
            return null;
        }
        try {
            PdfObject resource = resources.getResourceObject(PdfName.Font, new PdfName(name));
            if (!(resource instanceof PdfDictionary dict)) {
                return null;
            }
            if (fonts.byDict.containsKey(dict)) {
                return fonts.byDict.get(dict);
            }
            PdfFont resolved = PdfFontFactory.createFont(dict);
            fonts.byDict.put(dict, resolved);
            return resolved;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private PdfFont fallbackFont(FontScope fonts, String text, Stats stats) {
        stats.fontFallback = true;
        if (fontPath != null && !fontPath.isBlank()) {
            if (fonts.configuredFallback == null) {
                try {
                    fonts.configuredFallback = PdfFontFactory.createFont(fontPath, PdfEncodings.IDENTITY_H,
                            PdfFontFactory.EmbeddingStrategy.FORCE_EMBEDDED);
                } catch (IOException | RuntimeException e) {
                    log.error("pdf_text_edit_font result=UNAVAILABLE type={}", e.getClass().getSimpleName());
                    throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "PDF_FONT_UNAVAILABLE",
                            "The configured PDF text font is unavailable.");
                }
            }
            if (supports(fonts.configuredFallback, text)) {
                return fonts.configuredFallback;
            }
        }
        if (fonts.latinFallback == null) {
            try {
                fonts.latinFallback = PdfFontFactory.createFont(StandardFonts.HELVETICA);
            } catch (IOException | RuntimeException e) {
                log.error("pdf_text_edit_font result=UNAVAILABLE source=HELVETICA type={}",
                        e.getClass().getSimpleName());
                throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "PDF_FONT_UNAVAILABLE",
                        "The fallback Latin PDF font is unavailable.");
            }
        }
        if (supports(fonts.latinFallback, text)) {
            return fonts.latinFallback;
        }
        if (fonts.cjkFallback == null) {
            try {
                fonts.cjkFallback = PdfFontFactory.createFont("STSong-Light", "UniGB-UCS2-H");
            } catch (IOException | RuntimeException e) {
                log.warn("pdf_text_edit_font result=UNAVAILABLE source=STSong-Light type={}",
                        e.getClass().getSimpleName());
                fonts.cjkFallbackUnavailable = true;
            }
        }
        if (!fonts.cjkFallbackUnavailable && fonts.cjkFallback != null && supports(fonts.cjkFallback, text)) {
            return fonts.cjkFallback;
        }
        return null;
    }

    /** 单次请求内的字体缓存，避免把绑定到某个 PdfDocument 的字体对象泄漏到下一个请求。 */
    private static final class FontScope {
        private final Map<PdfDictionary, PdfFont> byDict = new IdentityHashMap<>();
        private PdfFont configuredFallback;
        private PdfFont latinFallback;
        private PdfFont cjkFallback;
        private boolean cjkFallbackUnavailable;
    }

    private static boolean canReuseFont(PdfFont font, String text) {
        if (!supports(font, text)) {
            return false;
        }
        try {
            for (String line : text.split("\n", -1)) {
                if (line.isEmpty()) {
                    continue;
                }
                byte[] encoded = font.convertToBytes(line);
                if (encoded == null || encoded.length == 0) {
                    return false;
                }
                String decoded = font.decode(new PdfString(encoded));
                if (decoded == null || decoded.indexOf('\uFFFD') >= 0
                        || !normalized(decoded).equals(normalized(line))) {
                    return false;
                }
            }
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean supports(PdfFont font, String text) {
        return text.codePoints().noneMatch(point -> {
            if (point == '\n' || point == '\r') {
                return false;
            }
            if (Character.isISOControl(point)) {
                return true;
            }
            return !font.containsGlyph(point);
        });
    }

    private record IndexedChange(int editIndex, Change change) {
    }

    private static float clamp(float value) {
        if (!Float.isFinite(value)) {
            return 0;
        }
        return Math.min(1f, Math.max(0f, value));
    }

    private static List<Change> validate(List<Change> changes) {
        if (changes == null || changes.isEmpty()) {
            throw ApiProblem.badRequest("Provide at least one text edit.");
        }
        if (changes.size() > MAX_CHANGES) {
            throw ApiProblem.badRequest("A single request accepts at most " + MAX_CHANGES + " text edits.");
        }
        for (Change change : changes) {
            if (change == null || change.pageIndex() < 0) {
                throw ApiProblem.badRequest("Text edits must reference a valid page.");
            }
            if (change.removed() && (change.rects() == null || change.rects().isEmpty())) {
                throw ApiProblem.badRequest("Removed text edits must reference 1-" + MAX_RECTS_PER_CHANGE
                        + " source rectangles.");
            }
            if (change.rects() != null) {
                if (change.rects().size() > MAX_RECTS_PER_CHANGE) {
                    throw ApiProblem.badRequest("Each text edit must reference at most " + MAX_RECTS_PER_CHANGE
                            + " source rectangles.");
                }
                for (Rect rect : change.rects()) {
                    if (rect == null || !Float.isFinite(rect.x1()) || !Float.isFinite(rect.y1())
                            || !Float.isFinite(rect.x2()) || !Float.isFinite(rect.y2())) {
                        throw ApiProblem.badRequest("Text edit rectangles must be finite numbers.");
                    }
                }
            }
            if (!Float.isFinite(change.x()) || !Float.isFinite(change.y())) {
                throw ApiProblem.badRequest("Text edit target position must be finite numbers.");
            }
            if (change.fontSize() != null
                    && (!Float.isFinite(change.fontSize()) || change.fontSize() <= 0 || change.fontSize() > MAX_FONT_SIZE)) {
                throw ApiProblem.badRequest("Text edit font size must be between 0 and " + MAX_FONT_SIZE + ".");
            }
            if (change.color() != null) {
                if (change.color().length != 3 || !Float.isFinite(change.color()[0])
                        || !Float.isFinite(change.color()[1]) || !Float.isFinite(change.color()[2])) {
                    throw ApiProblem.badRequest("Text edit color must be 3 finite RGB components.");
                }
            }
            if (change.rotation() != null && !Float.isFinite(change.rotation())) {
                throw ApiProblem.badRequest("Text edit rotation must be a finite number.");
            }
            if (change.text() != null && change.text().length() > MAX_TEXT) {
                throw ApiProblem.badRequest("Edited text is too long.");
            }
            if (!change.removed() && (change.text() == null || change.text().isEmpty())) {
                throw ApiProblem.badRequest("Edited text must not be empty unless it is removed.");
            }
        }
        return changes;
    }

    private record Draw(Change change, PdfPageTextScanner.TextCommand command) {
        float fontSize() {
            if (change.fontSize() != null && change.fontSize() > 0) {
                return change.fontSize();
            }
            return command == null ? 0 : command.fontSize();
        }
    }

    private static final class Stats {
        int pageCount;
        int erased;
        int covered;
        int added;
        int drawn;
        boolean coverFallback;
        boolean fontFallback;
    }
}
