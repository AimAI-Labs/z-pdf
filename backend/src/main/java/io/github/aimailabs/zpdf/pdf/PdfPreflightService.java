package io.github.aimailabs.zpdf.pdf;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfBoolean;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfIndirectReference;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfObject;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.canvas.parser.EventType;
import com.itextpdf.kernel.pdf.canvas.parser.PdfCanvasProcessor;
import com.itextpdf.kernel.pdf.canvas.parser.data.IEventData;
import com.itextpdf.kernel.pdf.canvas.parser.data.TextRenderInfo;
import com.itextpdf.kernel.pdf.canvas.parser.listener.IEventListener;
import org.springframework.stereotype.Component;

/**
 * PDF 签章与表单预检清单服务：面向工程排障输出 PASS / WARN / FAIL 检查结果及定位锚点。
 */
@Component
public class PdfPreflightService {
    private static final int MAX_TEXT_SAMPLE_PAGES = 30;
    private static final long LARGE_IMAGE_THRESHOLD_BYTES = 2L * 1024 * 1024;
    private static final PdfName NEED_APPEARANCES = new PdfName("NeedAppearances");
    private static final PdfName JAVA_SCRIPT = new PdfName("JavaScript");
    private static final PdfName JS = new PdfName("JS");
    private static final PdfName OPEN_ACTION = new PdfName("OpenAction");
    private static final PdfName AA = new PdfName("AA");
    private static final PdfName LAUNCH = new PdfName("Launch");
    private static final PdfName SUBMIT_FORM = new PdfName("SubmitForm");
    private static final PdfName IMPORT_DATA = new PdfName("ImportData");

    private final PdfInspection inspection;
    private final PdfFields fields;
    private final PdfResourceProfiler resourceProfiler;
    private final PdfLayerAnalyzer layerAnalyzer;

    public PdfPreflightService(
            PdfInspection inspection,
            PdfFields fields,
            PdfResourceProfiler resourceProfiler,
            PdfLayerAnalyzer layerAnalyzer) {
        this.inspection = inspection;
        this.fields = fields;
        this.resourceProfiler = resourceProfiler;
        this.layerAnalyzer = layerAnalyzer;
    }

    public PreflightReport check(Path path, long fileBytes) throws IOException {
        PdfInspection.Metadata metadata = inspection.inspect(path);
        PdfResourceProfiler.ResourceProfile profile = resourceProfiler.profile(path, fileBytes);
        List<PdfFields.Field> fieldList = metadata.format() == PdfInspection.Format.ACROFORM
                ? fields.read(path, false)
                : List.of();
        PdfLayerAnalyzer.Analysis layers = layerAnalyzer.analyze(path);

        List<CheckItem> items = new ArrayList<>();

        checkFonts(profile, items);
        checkImagesAndSize(profile, layers, items);
        checkSigningAndRevisions(metadata, fieldList, layers, items);

        inspection.read(path, (document, checkDeadline) -> {
            checkDeadline.run();
            checkTextFragmentation(document, checkDeadline, items);
            if (metadata.format() == PdfInspection.Format.ACROFORM) {
                checkAcroFormAppearances(document, items);
                checkWidgetGeometry(metadata, fieldList, items);
            }
            checkSecurityActions(document, checkDeadline, items);
            return null;
        });

        int passCount = 0;
        int warnCount = 0;
        int failCount = 0;
        for (CheckItem item : items) {
            switch (item.severity()) {
                case "FAIL" -> failCount++;
                case "WARN" -> warnCount++;
                default -> passCount++;
            }
        }
        int score = Math.max(0, Math.min(100, 100 - failCount * 18 - warnCount * 7));
        return new PreflightReport(score, passCount, warnCount, failCount, List.copyOf(items));
    }

    private static void checkFonts(PdfResourceProfiler.ResourceProfile profile, List<CheckItem> items) {
        List<PdfResourceProfiler.FontEntry> fonts = profile.fonts();
        if (fonts.isEmpty()) {
            items.add(new CheckItem(
                    "font-none",
                    "FONTS",
                    "PASS",
                    "未检测到字体字典（纯图像或无文字页）",
                    "文档未使用字体资源，不存在字体映射乱码风险。",
                    null, null, null, null));
            return;
        }

        List<PdfResourceProfiler.FontEntry> missingToUnicode = fonts.stream()
                .filter(f -> !f.hasToUnicode() && !f.standard14())
                .toList();
        if (!missingToUnicode.isEmpty()) {
            var first = missingToUnicode.getFirst();
            Integer firstPage = first.pages().isEmpty() ? null : first.pages().getFirst();
            items.add(new CheckItem(
                    "font-tounicode",
                    "FONTS",
                    "FAIL",
                    missingToUnicode.size() + " 个字体缺少 ToUnicode CMap",
                    "示例字体：" + first.name() + "。缺少 ToUnicode 会导致文本提取乱码及关键字定位盖章失效。",
                    "建议重新生成 PDF 并开启字形 ToUnicode 映射，或改用坐标/签名域定位方式。",
                    firstPage, null, first.objRef()));
        } else {
            items.add(new CheckItem(
                    "font-tounicode",
                    "FONTS",
                    "PASS",
                    "字体 ToUnicode 映射完整",
                    "所有非标准 14 字体均包含 ToUnicode CMap，文字提取与关键字定位可用。",
                    null, null, null, null));
        }

        List<PdfResourceProfiler.FontEntry> unembedded = fonts.stream()
                .filter(f -> !f.embedded() && !f.standard14())
                .toList();
        if (!unembedded.isEmpty()) {
            var first = unembedded.getFirst();
            Integer firstPage = first.pages().isEmpty() ? null : first.pages().getFirst();
            items.add(new CheckItem(
                    "font-embedded",
                    "FONTS",
                    "WARN",
                    unembedded.size() + " 个字体未嵌入文档",
                    "示例字体：" + first.name() + "。在不同终端或签章网关上可能回退为替代字体导致版式偏移。",
                    "建议导出 PDF 时启用字体子集嵌入（Embed Subset）。",
                    firstPage, null, first.objRef()));
        } else {
            items.add(new CheckItem(
                    "font-embedded",
                    "FONTS",
                    "PASS",
                    "字体嵌入检查通过",
                    "所有自定义字体均已嵌入文档内。",
                    null, null, null, null));
        }
    }

    private static void checkImagesAndSize(
            PdfResourceProfiler.ResourceProfile profile,
            PdfLayerAnalyzer.Analysis layers,
            List<CheckItem> items) {
        List<PdfResourceProfiler.ImageEntry> bigImages = profile.images().stream()
                .filter(img -> img.compressedBytes() >= LARGE_IMAGE_THRESHOLD_BYTES)
                .toList();
        if (!bigImages.isEmpty()) {
            var first = bigImages.getFirst();
            items.add(new CheckItem(
                    "size-large-images",
                    "SIZE",
                    "WARN",
                    "存在 " + bigImages.size() + " 张超大图片（≥ 2 MiB）",
                    "最大示例为第 " + first.pageNumber() + " 页 " + first.resourceName()
                            + "（" + first.pixelWidth() + "×" + first.pixelHeight() + "px）。",
                    "建议对印章或扫描背景进行降采样或采用 JPEG/JBIG2 压缩，防止超限或渲染卡顿。",
                    first.pageNumber(), null, first.objRef()));
        }

        if (layers.historyTruncated()) {
            items.add(new CheckItem(
                    "revisions-incomplete", "SIZE", "WARN", "仅分析了最新连续修订",
                    "已读取 " + layers.revisionCount() + " 层，更早的修订超出分析上限或无法连续解析。",
                    "仅比较可连续读取的相邻修订，不能据此推断完整历史。",
                    null, null, null));
        } else if (layers.revisionCount() > 1 && layers.totalBytes() > 0) {
            var last = layers.revisions().getLast();
            long firstBytes = layers.revisions().getFirst().cumulativeBytes();
            if (layers.revisions().size() >= 3 && (layers.totalBytes() - firstBytes) * 2 > layers.totalBytes()) {
                items.add(new CheckItem(
                        "size-revisions",
                        "SIZE",
                        "WARN",
                        "多轮增量保存导致历史修订占比较高（共 " + layers.revisionCount() + " 层）",
                        "末层累计 " + last.cumulativeBytes() + " bytes，历史增量可能包含被覆盖的旧对象。",
                        "若无需保留历史修订或签名，可使用「清洗净化」压扁为单层文档。",
                        null, null, null));
            }
        }
    }

    private static void checkSigningAndRevisions(
            PdfInspection.Metadata metadata,
            List<PdfFields.Field> fieldList,
            PdfLayerAnalyzer.Analysis layers,
            List<CheckItem> items) {
        if (metadata.format() == PdfInspection.Format.XFA || metadata.format() == PdfInspection.Format.HYBRID_XFA) {
            items.add(new CheckItem(
                    "signing-xfa",
                    "SIGNING",
                    "WARN",
                    "当前为 " + metadata.format().name() + " 动态/混合表单",
                    "动态 XFA 文档受规范限制，无法直接执行常规 AcroForm 签章与展平操作。",
                    "如需常规签章，建议先转为标准静态 PDF 或 AcroForm 文档。",
                    null, null, null));
        }

        if (metadata.hasSignature() && layers.revisionCount() > 1) {
            var lastLayer = layers.revisions().getLast();
            boolean tailUncovered = !"SIGNATURE".equals(lastLayer.kind())
                    && !"DSS_LTV".equals(lastLayer.kind());
            if (tailUncovered) {
                items.add(new CheckItem(
                        "signing-tail-update",
                        "SIGNING",
                        "WARN",
                        "已签名文档末尾存在非签章增量层（#" + lastLayer.revision() + "）",
                        "末层类型为 " + lastLayer.label() + "，可能触发下游验签工具“签后被修改”警告。",
                        "建议打开「签名验签」与「分层」面板核对 ByteRange 覆盖范围。",
                        null, null, null));
            } else {
                items.add(new CheckItem(
                        "signing-tail-ok",
                        "SIGNING",
                        "PASS",
                        "签名修订层结构正常",
                        "末层为签章或 DSS/LTV 增量层，未发现额外尾部修改。",
                        null, null, null, null));
            }
        } else if (!metadata.hasSignature()) {
            long unsignedSigFields = fieldList.stream()
                    .filter(f -> f.kind() == PdfFields.Kind.SIGNATURE)
                    .count();
            items.add(new CheckItem(
                    "signing-ready",
                    "SIGNING",
                    "PASS",
                    unsignedSigFields > 0
                            ? "检测到 " + unsignedSigFields + " 个未签名域"
                            : "文档尚未签名（可通过坐标或关键字定位签章）",
                    unsignedSigFields > 0
                            ? "签章时可直接选用预置签名域定位（UNSIGNED_FIELD）。"
                            : "未预置签名域，可采用关键字或画布坐标拾取定位。",
                    null, null, null, null));
        }
    }

    private static void checkTextFragmentation(
            PdfDocument document,
            Runnable checkDeadline,
            List<CheckItem> items) {
        int pagesToScan = Math.min(document.getNumberOfPages(), MAX_TEXT_SAMPLE_PAGES);
        int worstPage = -1;
        double worstRatio = 0;
        int worstTotalRuns = 0;

        for (int p = 1; p <= pagesToScan; p++) {
            checkDeadline.run();
            int[] stats = new int[2]; // [totalRuns, shortRuns]
            PdfCanvasProcessor processor = new PdfCanvasProcessor(new IEventListener() {
                @Override
                public void eventOccurred(IEventData data, EventType type) {
                    if (type == EventType.RENDER_TEXT && data instanceof TextRenderInfo tri) {
                        String text = tri.getText();
                        if (text != null && !text.isBlank()) {
                            stats[0]++;
                            if (text.strip().length() <= 2) {
                                stats[1]++;
                            }
                        }
                    }
                }

                @Override
                public Set<EventType> getSupportedEvents() {
                    return Set.of(EventType.RENDER_TEXT);
                }
            });
            try {
                processor.processPageContent(document.getPage(p));
            } catch (RuntimeException ignored) {
                continue;
            }
            if (stats[0] >= 60) {
                double ratio = (double) stats[1] / stats[0];
                if (ratio > worstRatio) {
                    worstRatio = ratio;
                    worstPage = p;
                    worstTotalRuns = stats[0];
                }
            }
        }

        if (worstPage > 0 && worstRatio >= 0.55) {
            items.add(new CheckItem(
                    "text-fragmentation",
                    "TEXT_SEARCH",
                    "WARN",
                    "第 " + worstPage + " 页存在较多单字/碎块文本切片（占比 " + Math.round(worstRatio * 100) + "%）",
                    "抽样统计该页共 " + worstTotalRuns + " 个渲染切片，过半切片 ≤2 字符，关键字签章可能出现跨指令断词。",
                    "可开启画布 X-Ray「文本断词切片边界」或使用「数据流」跨页检索核对断词情况。",
                    worstPage, null, null));
        } else {
            items.add(new CheckItem(
                    "text-fragmentation",
                    "TEXT_SEARCH",
                    "PASS",
                    "文本渲染切片连贯性良好",
                    "抽样页面未出现过度碎片化的单字文本切片。",
                    null, null, null, null));
        }
    }

    private static void checkAcroFormAppearances(PdfDocument document, List<CheckItem> items) {
        PdfDictionary catalog = document.getCatalog().getPdfObject();
        PdfDictionary form = catalog.getAsDictionary(PdfName.AcroForm);
        if (form == null) {
            return;
        }
        PdfBoolean needAp = form.getAsBoolean(NEED_APPEARANCES);
        if (needAp != null && needAp.getValue()) {
            items.add(new CheckItem(
                    "acroform-need-ap",
                    "ACROFORM",
                    "WARN",
                    "AcroForm 设置了 /NeedAppearances = true",
                    "部分阅读器或无头渲染器不会主动重生成外观流，可能导致表单回填后打印或盖章时字段内容空白。",
                    "使用本工作台写入字段会自动生成标准外观流；生产端也建议显式生成 /AP 外观流。",
                    null, null, refOf(form)));
        }

        int missingApCount = 0;
        String firstMissingField = null;
        Integer firstMissingPage = null;
        int pageCount = document.getNumberOfPages();
        for (int p = 1; p <= pageCount; p++) {
            PdfPage page = document.getPage(p);
            PdfArray annots = page.getPdfObject().getAsArray(PdfName.Annots);
            if (annots == null) {
                continue;
            }
            for (int i = 0; i < annots.size(); i++) {
                PdfDictionary annot = annots.getAsDictionary(i);
                if (annot == null || !PdfName.Widget.equals(annot.getAsName(PdfName.Subtype))) {
                    continue;
                }
                PdfObject v = annot.get(PdfName.V);
                PdfDictionary parent = annot.getAsDictionary(PdfName.Parent);
                if (v == null && parent != null) {
                    v = parent.get(PdfName.V);
                }
                PdfName ft = annot.getAsName(PdfName.FT);
                if (ft == null && parent != null) {
                    ft = parent.getAsName(PdfName.FT);
                }
                if (PdfName.Sig.equals(ft)) {
                    continue;
                }
                boolean hasValue = v != null && !v.isNull();
                PdfDictionary ap = annot.getAsDictionary(PdfName.AP);
                if (hasValue && (ap == null || !ap.containsKey(PdfName.N))) {
                    missingApCount++;
                    if (firstMissingField == null) {
                        var t = annot.getAsString(PdfName.T);
                        if (t == null && parent != null) {
                            t = parent.getAsString(PdfName.T);
                        }
                        firstMissingField = t != null ? t.toUnicodeString() : null;
                        firstMissingPage = p;
                    }
                }
            }
        }

        if (missingApCount > 0) {
            items.add(new CheckItem(
                    "acroform-missing-ap",
                    "ACROFORM",
                    "WARN",
                    missingApCount + " 个有值表单控件缺失 /AP/N 外观流",
                    "字段虽有 /V 值但缺渲染外观流，在 PDF/A 归档或部分签章叠加渲染中可能显示为空。",
                    "可通过表单编辑器重新回写或先展平（Flatten）生成确定外观。",
                    firstMissingPage, firstMissingField, null));
        } else {
            items.add(new CheckItem(
                    "acroform-ap-ok",
                    "ACROFORM",
                    "PASS",
                    "表单控件外观流完整",
                    "有值表单控件均包含 /AP/N 正常外观流。",
                    null, null, null, null));
        }
    }

    private static void checkWidgetGeometry(
            PdfInspection.Metadata metadata,
            List<PdfFields.Field> fieldList,
            List<CheckItem> items) {
        List<PdfInspection.PageGeometry> pageGeos = metadata.pages();
        int outOfBoundsCount = 0;
        Integer firstOutPage = null;
        String firstOutField = null;

        int overlapCount = 0;
        Integer firstOverlapPage = null;
        String firstOverlapField = null;

        List<List<FieldBox>> perPage = new ArrayList<>();
        for (int i = 0; i < metadata.pageCount(); i++) {
            perPage.add(new ArrayList<>());
        }

        for (PdfFields.Field field : fieldList) {
            for (var widget : field.widgets()) {
                int pageIdx = widget.pageIndex();
                if (pageIdx < 0 || pageIdx >= perPage.size() || widget.rect().size() < 4) {
                    continue;
                }
                double x1 = Math.min(widget.rect().get(0), widget.rect().get(2));
                double y1 = Math.min(widget.rect().get(1), widget.rect().get(3));
                double x2 = Math.max(widget.rect().get(0), widget.rect().get(2));
                double y2 = Math.max(widget.rect().get(1), widget.rect().get(3));
                perPage.get(pageIdx).add(new FieldBox(field.fullName(), x1, y1, x2, y2));

                if (pageIdx < pageGeos.size() && pageGeos.get(pageIdx).cropBox() != null) {
                    double[] crop = pageGeos.get(pageIdx).cropBox();
                    double cx = (x1 + x2) / 2.0;
                    double cy = (y1 + y2) / 2.0;
                    if (cx < crop[0] - 2 || cx > crop[2] + 2 || cy < crop[1] - 2 || cy > crop[3] + 2) {
                        outOfBoundsCount++;
                        if (firstOutPage == null) {
                            firstOutPage = pageIdx + 1;
                            firstOutField = field.fullName();
                        }
                    }
                }
            }
        }

        for (int p = 0; p < perPage.size(); p++) {
            List<FieldBox> boxes = perPage.get(p);
            for (int i = 0; i < boxes.size(); i++) {
                FieldBox a = boxes.get(i);
                for (int j = i + 1; j < boxes.size(); j++) {
                    FieldBox b = boxes.get(j);
                    if (a.name().equals(b.name())) {
                        continue;
                    }
                    double iw = Math.min(a.x2(), b.x2()) - Math.max(a.x1(), b.x1());
                    double ih = Math.min(a.y2(), b.y2()) - Math.max(a.y1(), b.y1());
                    if (iw > 0 && ih > 0) {
                        double inter = iw * ih;
                        double minArea = Math.min(a.area(), b.area());
                        if (minArea > 0 && inter / minArea > 0.35) {
                            overlapCount++;
                            if (firstOverlapPage == null) {
                                firstOverlapPage = p + 1;
                                firstOverlapField = a.name();
                            }
                        }
                    }
                }
            }
        }

        if (outOfBoundsCount > 0) {
            items.add(new CheckItem(
                    "acroform-out-of-bounds",
                    "ACROFORM",
                    "WARN",
                    outOfBoundsCount + " 个控件坐标超出页面可视区（CropBox）",
                    "示例控件：" + firstOutField + "（第 " + firstOutPage + " 页），页面预览中可能不可见。",
                    "可开启画布 X-Ray「AcroForm 字段与名称」核对实际位置。",
                    firstOutPage, firstOutField, null));
        }
        if (overlapCount > 0) {
            items.add(new CheckItem(
                    "acroform-overlap",
                    "ACROFORM",
                    "WARN",
                    "检测到 " + overlapCount + " 组不同字段控件严重重叠",
                    "首个示例位于第 " + firstOverlapPage + " 页字段 " + firstOverlapField + " 附近，易引发文字遮挡。",
                    "建议使用「表单拼装器」或模板编辑工具调整控件坐标。",
                    firstOverlapPage, firstOverlapField, null));
        }
    }

    private static void checkSecurityActions(
            PdfDocument document,
            Runnable checkDeadline,
            List<CheckItem> items) {
        PdfDictionary catalog = document.getCatalog().getPdfObject();
        List<String> hits = new ArrayList<>();
        Integer anchorPage = null;
        String anchorObjRef = null;

        if (catalog.containsKey(OPEN_ACTION)) {
            hits.add("Catalog /OpenAction");
            anchorObjRef = refOf(catalog.get(OPEN_ACTION, false));
        }
        if (catalog.containsKey(AA)) {
            hits.add("Catalog /AA");
            if (anchorObjRef == null) {
                anchorObjRef = refOf(catalog.get(AA, false));
            }
        }
        PdfDictionary names = catalog.getAsDictionary(PdfName.Names);
        if (names != null && names.containsKey(JAVA_SCRIPT)) {
            hits.add("/Names/JavaScript");
            if (anchorObjRef == null) {
                anchorObjRef = refOf(names.get(JAVA_SCRIPT, false));
            }
        }

        int pageCount = document.getNumberOfPages();
        for (int p = 1; p <= pageCount; p++) {
            checkDeadline.run();
            PdfDictionary pageDict = document.getPage(p).getPdfObject();
            if (pageDict.containsKey(AA)) {
                hits.add("第 " + p + " 页 /AA");
                if (anchorPage == null) {
                    anchorPage = p;
                }
            }
            PdfArray annots = pageDict.getAsArray(PdfName.Annots);
            if (annots == null) {
                continue;
            }
            for (int i = 0; i < annots.size(); i++) {
                PdfDictionary annot = annots.getAsDictionary(i);
                if (annot == null) {
                    continue;
                }
                PdfDictionary action = annot.getAsDictionary(PdfName.A);
                if (action != null && isRiskyAction(action)) {
                    hits.add("第 " + p + " 页批注动作");
                    if (anchorPage == null) {
                        anchorPage = p;
                    }
                    if (anchorObjRef == null) {
                        anchorObjRef = refOf(annot);
                    }
                }
            }
        }

        if (!hits.isEmpty()) {
            String summary = String.join("、", hits.stream().limit(4).toList());
            items.add(new CheckItem(
                    "security-active-actions",
                    "SECURITY",
                    "WARN",
                    "检测到脚本或自动触发动作（" + hits.size() + " 处）",
                    "命中位置：" + summary + "。内含脚本或外链动作可能在归档或签章合规校验时被拦截。",
                    "可使用「清洗净化」一键剥离 JavaScript、OpenAction 与附加触发动作。",
                    anchorPage, null, anchorObjRef));
        } else {
            items.add(new CheckItem(
                    "security-active-actions",
                    "SECURITY",
                    "PASS",
                    "未检测到内嵌脚本或自动触发动作",
                    "Catalog 与页面字典均未包含 /JavaScript、/OpenAction 或 /AA 触发器。",
                    null, null, null, null));
        }
    }

    private static boolean isRiskyAction(PdfDictionary action) {
        PdfName s = action.getAsName(PdfName.S);
        return JAVA_SCRIPT.equals(s) || LAUNCH.equals(s) || SUBMIT_FORM.equals(s)
                || IMPORT_DATA.equals(s) || PdfName.URI.equals(s) || action.containsKey(JS);
    }

    private static String refOf(PdfObject obj) {
        if (obj instanceof PdfIndirectReference ref) {
            return ref.getObjNumber() + " " + ref.getGenNumber() + " R";
        }
        if (obj != null && obj.getIndirectReference() != null) {
            var ref = obj.getIndirectReference();
            return ref.getObjNumber() + " " + ref.getGenNumber() + " R";
        }
        return null;
    }

    private record FieldBox(String name, double x1, double y1, double x2, double y2) {
        double area() {
            return Math.max(0.0, (x2 - x1) * (y2 - y1));
        }
    }

    public record CheckItem(
            String id,
            String category,
            String severity,
            String title,
            String detail,
            String suggestion,
            Integer anchorPage,
            String anchorField,
            String anchorObjRef) {
    }

    public record PreflightReport(
            int score,
            int passCount,
            int warnCount,
            int failCount,
            List<CheckItem> items) {
    }
}
