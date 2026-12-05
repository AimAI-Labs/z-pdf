package io.github.aimailabs.zpdf.composer;

import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.round1;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfName;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParseMode;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParseResponse;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParseSource;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParsedControl;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParsedPage;
import io.github.aimailabs.zpdf.pdf.PdfInspection;
import io.github.aimailabs.zpdf.pdf.PdfTempWorkspace;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 独立无状态模板解析引擎：依次支持标准 AcroForm、XFA 表单与纯矢量/文字版面智能拆解，
 * 仅用于提取控件结构元数据，绝不落盘保存用户文档。
 */
@Service
public class PdfTemplateParserService {
    private static final Logger log = LoggerFactory.getLogger(PdfTemplateParserService.class);

    private static final TemplateParsingStrategy ACRO_FORM = new AcroFormTemplateStrategy();
    private static final TemplateParsingStrategy XFA = new XfaTemplateStrategy();
    private static final TemplateParsingStrategy VISUAL = new VisualTemplateStrategy();
    private static final TemplateParsingStrategy TABLE_BLOCKS = new TableBlockTemplateStrategy();

    private final PdfTempWorkspace workspace;
    private final PdfInspection inspection;

    public PdfTemplateParserService(PdfTempWorkspace workspace, PdfInspection inspection) {
        this.workspace = workspace;
        this.inspection = inspection;
    }

    public ParseResponse parse(String originalFilename, InputStream input, UUID traceId) throws IOException {
        return parse(originalFilename, input, ParseMode.AUTO, traceId);
    }

    public ParseResponse parse(String originalFilename, InputStream input, ParseMode mode, UUID traceId)
            throws IOException {
        long started = System.nanoTime();
        String safeName = sanitizeFilename(originalFilename);
        ParseMode effectiveMode = mode == null ? ParseMode.AUTO : mode;

        try (var temp = workspace.allocate()) {
            var captured = temp.capture(input);
            ParseResponse response = inspection.read(captured.path(), document -> {
                int pageCount = document.getNumberOfPages();
                List<ParsedPage> pages = readPages(document);

                if (effectiveMode == ParseMode.TABLE_CELLS) {
                    List<ParsedControl> tableBlocks = TABLE_BLOCKS.parse(document, pages).controls();
                    String notice = tableBlocks.isEmpty()
                            ? "未在该 PDF 中检测到闭合表格框线，请切换「智能字段拆分」或作为参考底图使用。"
                            : "已按表格框线拆分为可整体复用的表格区块（保留框线、文字排版与内部填报项）。";
                    return new ParseResponse(safeName, ParseSource.TABLE_CELLS, pageCount, pages, tableBlocks, notice);
                }

                boolean hasXfa = hasXfaDictionary(document);
                List<ParsedControl> acroControls = ACRO_FORM.parse(document, pages).controls();
                if (!acroControls.isEmpty() && !hasXfa) {
                    return new ParseResponse(safeName, ParseSource.ACROFORM, pageCount, pages, acroControls,
                            "已识别标准 AcroForm 交互表单控件。");
                }

                if (hasXfa) {
                    var xfaResult = XFA.parse(document, pages);
                    if (!xfaResult.controls().isEmpty()) {
                        List<ParsedPage> effectivePages = xfaResult.pages().isEmpty() ? pages : xfaResult.pages();
                        return new ParseResponse(safeName, ParseSource.XFA, effectivePages.size(), effectivePages,
                                xfaResult.controls(), "已从 XFA 表单模板中解析出交互控件与布局结构。");
                    }
                }

                if (!acroControls.isEmpty()) {
                    return new ParseResponse(safeName, ParseSource.ACROFORM, pageCount, pages, acroControls,
                            "已从混合表单中提取 AcroForm 交互控件。");
                }

                List<ParsedControl> visualControls = VISUAL.parse(document, pages).controls();
                if (!visualControls.isEmpty()) {
                    return new ParseResponse(safeName, ParseSource.LAYOUT_INFERRED, pageCount, pages, visualControls,
                            "未含交互表单域，已根据页面表格线、下划线与文字排版智能拆解出可复用控件。");
                }

                return new ParseResponse(safeName, ParseSource.IMAGE_ONLY, pageCount, pages, List.of(),
                        "该 PDF 为纯图形或扫描图片页面。可将页面作为参考底图载入画布，对照摆放控件并保存到项目文件夹。");
            });

            log.info("pdf_op action=COMPOSE_PARSE result=SUCCEEDED traceId={} mode={} bytes={} pages={} source={} controls={} durationMs={}",
                    traceId, effectiveMode, captured.size(), response.pageCount(), response.source(),
                    response.controls().size(), elapsedMs(started));
            return response;
        }
    }

    private static List<ParsedPage> readPages(PdfDocument document) {
        int count = document.getNumberOfPages();
        List<ParsedPage> pages = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            Rectangle crop = document.getPage(i).getCropBox();
            pages.add(new ParsedPage(i, round1(crop.getWidth()), round1(crop.getHeight())));
        }
        return pages;
    }

    private static boolean hasXfaDictionary(PdfDocument document) {
        var catalog = document.getCatalog().getPdfObject();
        var form = catalog.getAsDictionary(PdfName.AcroForm);
        return form != null && form.containsKey(PdfName.XFA);
    }

    private static String sanitizeFilename(String name) {
        if (name == null || name.isBlank()) {
            return "template.pdf";
        }
        String base = name.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1);
        StringBuilder clean = new StringBuilder();
        base.codePoints()
                .filter(cp -> !Character.isISOControl(cp) && Character.getType(cp) != Character.FORMAT)
                .limit(180)
                .forEach(clean::appendCodePoint);
        String result = clean.toString().strip();
        return result.isEmpty() ? "template.pdf" : result;
    }

    private static long elapsedMs(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000L;
    }
}
