package io.github.aimailabs.zpdf.pdf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

    /** 单条文本编辑：命中矩形组、新文本、目标基线起点与字号，removed 表示仅删除不重绘。 */
    public record Change(int pageIndex, List<Rect> rects, String text, float x, float y, Float fontSize,
            boolean removed, String original) {
        public Change(int pageIndex, List<Rect> rects, String text, float x, float y, Float fontSize, boolean removed) {
            this(pageIndex, rects, text, x, y, fontSize, removed, null);
        }
    }

    public record Outcome(int pageCount, int erased, int covered, int drawn, boolean coverFallback,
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
            Map<Integer, List<Change>> byPage = new LinkedHashMap<>();
            for (Change change : validated) {
                byPage.computeIfAbsent(change.pageIndex(), key -> new ArrayList<>()).add(change);
            }
            for (var entry : byPage.entrySet()) {
                fonts.byName.clear(); // Font names are local to the page's resource dictionary.
                processPage(document, document.getPage(entry.getKey() + 1), entry.getValue(), stats, fonts);
            }
            stats.pageCount = pageCount;
        });
        log.debug("pdf_text_edit action=APPLY changes={} erased={} covered={} drawn={} coverFallback={} "
                + "fontFallback={}", validated.size(), stats.erased, stats.covered, stats.drawn,
                stats.coverFallback, stats.fontFallback);
        return new Outcome(stats.pageCount, stats.erased, stats.covered, stats.drawn, stats.coverFallback,
                stats.fontFallback);
    }

    private void processPage(PdfDocument document, PdfPage page, List<Change> changes, Stats stats,
            FontScope fonts) {
        byte[] raw = page.getContentBytes();
        byte[] erased = raw;
        PdfPageTextScanner.Scan scan = PdfPageTextScanner.scan(page, raw);
        List<PdfPageTextScanner.TextCommand> commands = scan.commands();
        boolean[] claimed = new boolean[commands.size()];
        List<PdfPageTextScanner.Replacement> replacements = new ArrayList<>();
        List<Change> coverRegions = new ArrayList<>();
        List<Draw> draws = new ArrayList<>();

        for (Change change : changes) {
            var matches = matchBlock(commands, claimed, change);
            if (!matches.isEmpty()) {
                var command = commands.get(matches.getFirst());
                for (int hit : matches) {
                    claimed[hit] = true;
                    replacements.addAll(commands.get(hit).replacements());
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

        if (!replacements.isEmpty() && scan.supported()) {
            byte[] rewritten = rewrite(raw, replacements);
            if (rewritten == null) throw ambiguousText();
            erased = rewritten;
        }

        boolean needDraw = !coverRegions.isEmpty() || !draws.isEmpty();
        if (erased == raw && !needDraw) {
            return;
        }
        PdfStream drawStream = null;
        if (needDraw) {
            PdfResources resources = page.getResources();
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
        float size = draw.fontSize();
        if (size <= 0) {
            size = DEFAULT_FONT_SIZE;
        }
        PdfFont font = draw.command == null ? null : fontFor(fonts, resources, draw.command.fontName());
        if (font == null || !supports(font, text)) {
            font = fallbackFont(fonts, stats);
        }
        if (font == null || !supports(font, text)) {
            throw new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "FONT_MISSING_GLYPH",
                    "The edited text contains characters no available PDF font can render.");
        }
        float[] color = draw.command == null || draw.command.fillColor() == null
                ? new float[] { 0, 0, 0 }
                : draw.command.fillColor();
        canvas.saveState();
        canvas.setFillColor(new DeviceRgb(clamp(color[0]), clamp(color[1]), clamp(color[2])));
        canvas.beginText();
        canvas.setFontAndSize(font, size);
        canvas.setTextMatrix(1, 0, 0, 1, draw.change.x(), draw.change.y());
        canvas.showText(text);
        canvas.endText();
        canvas.restoreState();
        stats.drawn++;
    }

    private static List<Integer> matchBlock(List<PdfPageTextScanner.TextCommand> commands, boolean[] claimed,
            Change change) {
        var hits = new ArrayList<Integer>();
        boolean[] covered = new boolean[change.rects().size()];
        float blockLeft = change.rects().stream().map(rect -> Math.min(rect.x1(), rect.x2()))
                .min(Float::compare).orElseThrow();
        float right = change.rects().stream().map(rect -> Math.max(rect.x1(), rect.x2())).max(Float::compare).orElseThrow();
        for (int index = 0; index < commands.size(); index++) {
            var command = commands.get(index);
            boolean intersects = false;
            for (int i = 0; i < covered.length; i++) {
                Rect rect = change.rects().get(i);
                float left = Math.min(rect.x1(), rect.x2());
                float end = Math.max(rect.x1(), rect.x2());
                if (command.x() >= end - 0.1f || command.endX() <= left + 0.1f
                        || !rect.containsBaseline(command.y())) continue;
                if (claimed[index] || command.x() < blockLeft - HIT_EPSILON || command.endX() > right + HIT_EPSILON) {
                    throw ambiguousText();
                }
                intersects = true;
                covered[i] = true;
            }
            if (intersects) hits.add(index);
        }
        if (hits.isEmpty()) return hits;
        for (boolean matched : covered) {
            if (!matched) throw ambiguousText();
        }
        hits.sort(Comparator.comparingDouble(i -> commands.get(i).x()));
        var original = new StringBuilder();
        float previousEnd = Float.NEGATIVE_INFINITY;
        for (int hit : hits) {
            var command = commands.get(hit);
            if (command.x() < previousEnd - HIT_EPSILON) throw ambiguousText();
            original.append(command.text());
            previousEnd = command.endX();
        }
        if (change.original() != null && !normalized(original.toString()).equals(normalized(change.original()))) {
            throw ambiguousText();
        }
        return hits;
    }

    private static String normalized(String text) {
        return java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC).replaceAll("(?U)\\s+", "");
    }

    private static ApiProblem ambiguousText() {
        return new ApiProblem(HttpStatus.CONFLICT, "AMBIGUOUS_TEXT_BLOCK",
                "Cannot match the full source text without changing nearby text.");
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


    private PdfFont fontFor(FontScope fonts, PdfResources resources, String name) {
        if (name == null) {
            return null;
        }
        if (fonts.byName.containsKey(name)) {
            return fonts.byName.get(name);
        }
        PdfFont resolved = null;
        try {
            PdfObject resource = resources.getResourceObject(PdfName.Font, new PdfName(name));
            PdfDictionary dictionary = resource instanceof PdfDictionary dict ? dict : null;
            resolved = dictionary == null ? null : PdfFontFactory.createFont(dictionary);
        } catch (RuntimeException e) {
            resolved = null;
        }
        fonts.byName.put(name, resolved);
        return resolved;
    }

    private PdfFont fallbackFont(FontScope fonts, Stats stats) {
        if (fonts.fallback == null) {
            try {
                fonts.fallback = fontPath.isBlank()
                        ? PdfFontFactory.createFont(StandardFonts.HELVETICA)
                        : PdfFontFactory.createFont(fontPath, PdfEncodings.IDENTITY_H,
                                PdfFontFactory.EmbeddingStrategy.FORCE_EMBEDDED);
            } catch (IOException | RuntimeException e) {
                log.error("pdf_text_edit_font result=UNAVAILABLE type={}", e.getClass().getSimpleName());
                throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "PDF_FONT_UNAVAILABLE",
                        "The configured PDF text font is unavailable.");
            }
        }
        stats.fontFallback = true;
        return fonts.fallback;
    }

    /** 单次请求内的字体缓存，避免把绑定到某个 PdfDocument 的字体对象泄漏到下一个请求。 */
    private static final class FontScope {
        private final Map<String, PdfFont> byName = new LinkedHashMap<>();
        private PdfFont fallback;
    }

    private static boolean supports(PdfFont font, String text) {
        return text.codePoints().noneMatch(point -> point != '\n' && !font.containsGlyph(point));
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
            if (change.rects() == null || change.rects().isEmpty() || change.rects().size() > MAX_RECTS_PER_CHANGE) {
                throw ApiProblem.badRequest("Each text edit must reference 1-" + MAX_RECTS_PER_CHANGE
                        + " source rectangles.");
            }
            for (Rect rect : change.rects()) {
                if (rect == null || !Float.isFinite(rect.x1()) || !Float.isFinite(rect.y1())
                        || !Float.isFinite(rect.x2()) || !Float.isFinite(rect.y2())) {
                    throw ApiProblem.badRequest("Text edit rectangles must be finite numbers.");
                }
            }
            if (!Float.isFinite(change.x()) || !Float.isFinite(change.y())) {
                throw ApiProblem.badRequest("Text edit target position must be finite numbers.");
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
        int drawn;
        boolean coverFallback;
        boolean fontFallback;
    }
}
