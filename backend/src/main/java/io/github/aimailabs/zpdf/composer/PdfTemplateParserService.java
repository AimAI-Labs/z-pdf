package io.github.aimailabs.zpdf.composer;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import com.itextpdf.forms.PdfAcroForm;
import com.itextpdf.forms.fields.PdfChoiceFormField;
import com.itextpdf.forms.fields.PdfFormField;
import com.itextpdf.forms.fields.PdfTextFormField;
import com.itextpdf.kernel.font.PdfFont;
import com.itextpdf.kernel.geom.IShape;
import com.itextpdf.kernel.geom.Line;
import com.itextpdf.kernel.geom.LineSegment;
import com.itextpdf.kernel.geom.Matrix;
import com.itextpdf.kernel.geom.Point;
import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.geom.Subpath;
import com.itextpdf.kernel.geom.Vector;
import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfObject;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.PdfStream;
import com.itextpdf.kernel.pdf.PdfString;
import com.itextpdf.kernel.pdf.annot.PdfWidgetAnnotation;
import com.itextpdf.kernel.pdf.canvas.parser.EventType;
import com.itextpdf.kernel.pdf.canvas.parser.PdfCanvasProcessor;
import com.itextpdf.kernel.pdf.canvas.parser.data.IEventData;
import com.itextpdf.kernel.pdf.canvas.parser.data.PathRenderInfo;
import com.itextpdf.kernel.pdf.canvas.parser.data.TextRenderInfo;
import com.itextpdf.kernel.pdf.canvas.parser.listener.IEventListener;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ControlKind;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.LabelPosition;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.Option;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParseResponse;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParseSource;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParsedControl;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParsedPage;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.TextAlign;
import io.github.aimailabs.zpdf.pdf.PdfInspection;
import io.github.aimailabs.zpdf.pdf.PdfTempWorkspace;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/**
 * 独立无状态模板解析引擎：依次支持标准 AcroForm、XFA 表单与纯矢量/文字版面智能拆解，
 * 仅用于提取控件结构元数据，绝不落盘保存用户文档。
 */
@Service
public class PdfTemplateParserService {
    private static final Logger log = LoggerFactory.getLogger(PdfTemplateParserService.class);
    private static final int MAX_CONTROLS = 300;
    private static final int MAX_XFA_DEPTH = 64;
    private static final Pattern DIM_PATTERN = Pattern.compile("^\\s*(-?\\d+(?:\\.\\d+)?)\\s*(pt|in|mm|cm)?\\s*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern XML_DECL = Pattern.compile("^\\s*<\\?xml\\b[^>]*\\?>\\s*", Pattern.CASE_INSENSITIVE);
    private static final Pattern TRAILING_COLON = Pattern.compile("[:：\\s*＊]+$");
    private static final Pattern UNDERLINE_RUN = Pattern.compile("_{3,}");
    private static final Pattern CHECK_GLYPH = Pattern.compile("[□☐☑☒○◯]");

    private final PdfTempWorkspace workspace;
    private final PdfInspection inspection;

    public PdfTemplateParserService(PdfTempWorkspace workspace, PdfInspection inspection) {
        this.workspace = workspace;
        this.inspection = inspection;
    }

    public ParseResponse parse(String originalFilename, InputStream input, UUID traceId) throws IOException {
        long started = System.nanoTime();
        String safeName = sanitizeFilename(originalFilename);

        try (var temp = workspace.allocate()) {
            var captured = temp.capture(input);
            ParseResponse response = inspection.read(captured.path(), document -> {
                int pageCount = document.getNumberOfPages();
                List<ParsedPage> pages = readPages(document);

                boolean hasXfa = hasXfaDictionary(document);
                List<ParsedControl> acroControls = parseAcroForm(document, pages);
                if (!acroControls.isEmpty() && !hasXfa) {
                    return new ParseResponse(safeName, ParseSource.ACROFORM, pageCount, pages, acroControls,
                            "已识别标准 AcroForm 交互表单控件。");
                }

                if (hasXfa) {
                    XfaParseResult xfaResult = parseXfaTemplate(document, pages);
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

                List<ParsedControl> visualControls = parseVisualLayout(document, pages);
                if (!visualControls.isEmpty()) {
                    return new ParseResponse(safeName, ParseSource.LAYOUT_INFERRED, pageCount, pages, visualControls,
                            "未含交互表单域，已根据页面表格线、下划线与文字排版智能拆解出可复用控件。");
                }

                return new ParseResponse(safeName, ParseSource.IMAGE_ONLY, pageCount, pages, List.of(),
                        "该 PDF 为纯图形或扫描图片页面。可将页面作为参考底图载入画布，对照摆放控件并保存到项目文件夹。");
            });

            log.info("pdf_op action=COMPOSE_PARSE result=SUCCEEDED traceId={} bytes={} pages={} source={} controls={} durationMs={}",
                    traceId, captured.size(), response.pageCount(), response.source(), response.controls().size(),
                    elapsedMs(started));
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

    // ==================== 策略 1：AcroForm 解析 ====================

    private static List<ParsedControl> parseAcroForm(PdfDocument document, List<ParsedPage> pages) {
        PdfAcroForm form = PdfAcroForm.getAcroForm(document, false);
        if (form == null) {
            return List.of();
        }
        Map<PdfDictionary, Integer> widgetPages = indexWidgets(document);
        Map<Integer, List<TextSpan>> pageTexts = new HashMap<>();
        List<ParsedControl> result = new ArrayList<>();
        int[] seq = { 0 };

        for (var entry : form.getAllFormFields().entrySet()) {
            if (result.size() >= MAX_CONTROLS) {
                break;
            }
            String fullName = entry.getKey();
            PdfFormField field = entry.getValue();
            if (fullName == null || fullName.isBlank() || !field.getChildFormFields().isEmpty()) {
                continue;
            }
            List<PdfWidgetAnnotation> widgets = field.getWidgets();
            if (widgets.isEmpty()) {
                continue;
            }

            if (PdfName.Btn.equals(field.getFormType()) && field.getFieldFlag(1 << 15)) {
                ParsedControl radio = buildAcroRadio(document, fullName, field, widgets, widgetPages, pages, pageTexts,
                        seq);
                if (radio != null) {
                    result.add(radio);
                }
                continue;
            }

            PdfWidgetAnnotation primary = widgets.getFirst();
            Integer pageNumber = widgetPages.get(primary.getPdfObject());
            if (pageNumber == null || pageNumber < 1 || pageNumber > pages.size()) {
                continue;
            }
            Box box = toTopLeftBox(document.getPage(pageNumber).getCropBox(), primary.getRectangle());
            if (box == null) {
                continue;
            }
            List<TextSpan> spans = pageTexts.computeIfAbsent(pageNumber,
                    p -> extractSimpleTextSpans(document.getPage(p)));
            String alt = cleanLabel(field.getAlternativeName() == null ? "" : field.getAlternativeName().toUnicodeString());
            String label = !alt.isEmpty() ? alt : firstNonBlank(findNearbyLabel(spans, box), fullName);

            ControlKind kind = null;
            boolean multiline = false;
            Integer maxLength = null;
            Object defaultValue = null;
            List<Option> options = null;
            String placeholder = null;

            if (field instanceof PdfTextFormField text && !text.isPassword() && !text.isFileSelect()) {
                multiline = text.isMultiline();
                kind = multiline ? ControlKind.TEXTAREA
                        : looksLikeDate(fullName, label) ? ControlKind.DATE : ControlKind.TEXT;
                int limit = text.getMaxLen();
                if (limit > 0) {
                    maxLength = Math.min(limit, 4096);
                }
                PdfObject raw = field.getValue();
                if (raw instanceof PdfString str) {
                    defaultValue = str.toUnicodeString();
                }
            } else if (PdfName.Sig.equals(field.getFormType())) {
                kind = ControlKind.SIGNATURE;
                placeholder = "签章处";
            } else if (field instanceof PdfChoiceFormField choice) {
                kind = ControlKind.SELECT;
                options = extractChoiceOptions(field.getPdfObject().getAsArray(PdfName.Opt));
                PdfObject raw = field.getValue();
                if (raw instanceof PdfString str) {
                    defaultValue = str.toUnicodeString();
                }
            } else if (PdfName.Btn.equals(field.getFormType()) && !field.getFieldFlag(1 << 16)) {
                kind = ControlKind.CHECKBOX;
                PdfObject raw = field.getValue();
                defaultValue = raw instanceof PdfName state && !PdfName.OFF.equals(state);
            }

            if (kind == null) {
                continue;
            }

            result.add(new ParsedControl(
                    "acro-" + pageNumber + "-" + (++seq[0]),
                    fullName,
                    label,
                    kind,
                    pageNumber,
                    box.x(),
                    box.y(),
                    box.width(),
                    box.height(),
                    defaultValue,
                    field.isRequired(),
                    field.isReadOnly(),
                    maxLength,
                    10.5f,
                    false,
                    TextAlign.LEFT,
                    LabelPosition.NONE,
                    null,
                    options,
                    null,
                    placeholder));
        }
        return result;
    }

    private static ParsedControl buildAcroRadio(PdfDocument document, String fullName, PdfFormField field,
            List<PdfWidgetAnnotation> widgets, Map<PdfDictionary, Integer> widgetPages, List<ParsedPage> pages,
            Map<Integer, List<TextSpan>> pageTexts, int[] seq) {
        Integer pageNumber = null;
        List<Box> boxes = new ArrayList<>();
        List<Option> options = new ArrayList<>();

        for (int i = 0; i < widgets.size(); i++) {
            PdfWidgetAnnotation widget = widgets.get(i);
            Integer p = widgetPages.get(widget.getPdfObject());
            if (p == null || p < 1 || p > pages.size()) {
                continue;
            }
            if (pageNumber == null) {
                pageNumber = p;
            } else if (!pageNumber.equals(p)) {
                continue;
            }
            Box box = toTopLeftBox(document.getPage(p).getCropBox(), widget.getRectangle());
            if (box == null) {
                continue;
            }
            boxes.add(box);
            String onState = extractButtonOnState(widget);
            String export = onState != null ? onState : "opt_" + (i + 1);
            List<TextSpan> spans = pageTexts.computeIfAbsent(p, idx -> extractSimpleTextSpans(document.getPage(idx)));
            String optLabel = firstNonBlank(findNearbyLabel(spans, box), export);
            options.add(new Option(export, optLabel));
        }

        if (pageNumber == null || boxes.isEmpty()) {
            return null;
        }
        float minX = (float) boxes.stream().mapToDouble(Box::x).min().orElse(0);
        float minY = (float) boxes.stream().mapToDouble(Box::y).min().orElse(0);
        float maxX = (float) boxes.stream().mapToDouble(b -> b.x() + b.width()).max().orElse(120);
        float maxY = (float) boxes.stream().mapToDouble(b -> b.y() + b.height()).max().orElse(26);
        float spanX = maxX - minX;
        float spanY = maxY - minY;
        boolean vertical = boxes.size() > 1 && spanY > spanX * 1.2f;

        String alt = cleanLabel(field.getAlternativeName() == null ? "" : field.getAlternativeName().toUnicodeString());
        String label = !alt.isEmpty() ? alt : fullName;
        String defaultVal = field.getValue() instanceof PdfName name && !PdfName.OFF.equals(name)
                ? name.getValue()
                : null;

        return new ParsedControl(
                "acro-" + pageNumber + "-" + (++seq[0]),
                fullName,
                label,
                ControlKind.RADIO,
                pageNumber,
                round1(minX),
                round1(minY),
                round1(Math.max(vertical ? 140f : Math.max(180f, spanX + 56f), spanX + 20f)),
                round1(Math.max(vertical ? Math.max(54f, spanY + 12f) : 26f, spanY + 8f)),
                defaultVal,
                field.isRequired(),
                field.isReadOnly(),
                null,
                10.5f,
                false,
                TextAlign.LEFT,
                LabelPosition.NONE,
                null,
                options,
                vertical ? "vertical" : "horizontal",
                null);
    }

    private static Map<PdfDictionary, Integer> indexWidgets(PdfDocument document) {
        Map<PdfDictionary, Integer> pages = new HashMap<>();
        for (int p = 1; p <= document.getNumberOfPages(); p++) {
            PdfArray annots = document.getPage(p).getPdfObject().getAsArray(PdfName.Annots);
            if (annots == null) {
                continue;
            }
            for (int i = 0; i < annots.size(); i++) {
                PdfDictionary dict = annots.getAsDictionary(i);
                if (dict != null && PdfName.Widget.equals(dict.getAsName(PdfName.Subtype))) {
                    pages.putIfAbsent(dict, p);
                }
            }
        }
        return pages;
    }

    private static String extractButtonOnState(PdfWidgetAnnotation widget) {
        PdfDictionary ap = widget.getPdfObject().getAsDictionary(PdfName.AP);
        PdfDictionary normal = ap == null ? null : ap.getAsDictionary(PdfName.N);
        if (normal == null) {
            return null;
        }
        for (PdfName key : normal.keySet()) {
            if (!PdfName.OFF.equals(key)) {
                return key.getValue();
            }
        }
        return null;
    }

    private static List<Option> extractChoiceOptions(PdfArray raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<Option> options = new ArrayList<>();
        for (int i = 0; i < raw.size() && options.size() < 50; i++) {
            PdfString str = raw.getAsString(i);
            if (str != null) {
                String v = str.toUnicodeString();
                options.add(new Option(v, v));
                continue;
            }
            PdfArray pair = raw.getAsArray(i);
            if (pair != null && pair.size() >= 2) {
                PdfString v = pair.getAsString(0);
                PdfString l = pair.getAsString(1);
                if (v != null && l != null) {
                    options.add(new Option(v.toUnicodeString(), l.toUnicodeString()));
                }
            }
        }
        return options;
    }

    // ==================== 策略 2：XFA <template> 解析 ====================

    private record XfaParseResult(List<ParsedPage> pages, List<ParsedControl> controls) {
    }

    private static XfaParseResult parseXfaTemplate(PdfDocument document, List<ParsedPage> pdfPages) {
        var catalog = document.getCatalog().getPdfObject();
        var form = catalog.getAsDictionary(PdfName.AcroForm);
        PdfObject xfaObj = form == null ? null : form.get(PdfName.XFA);
        if (xfaObj == null) {
            return new XfaParseResult(List.of(), List.of());
        }

        Map<String, String> packets = readXfaPackets(xfaObj);
        Document templateDoc = parseXfaPacketDoc(packets.get("template"), packets.get("xdp:xdp"));
        if (templateDoc == null) {
            return new XfaParseResult(List.of(), List.of());
        }

        Element templateRoot = findElementByLocalName(templateDoc.getDocumentElement(), "template");
        if (templateRoot == null) {
            return new XfaParseResult(List.of(), List.of());
        }

        Map<String, String> datasetValues = readDatasetsValues(packets.get("datasets"), packets.get("xdp:xdp"));
        List<ParsedPage> templatePages = readXfaPageAreas(templateRoot);
        float defaultPageW = !templatePages.isEmpty() ? templatePages.getFirst().width()
                : (!pdfPages.isEmpty() ? pdfPages.getFirst().width() : 595f);
        float defaultPageH = !templatePages.isEmpty() ? templatePages.getFirst().height()
                : (!pdfPages.isEmpty() ? pdfPages.getFirst().height() : 842f);

        List<ParsedControl> controls = new ArrayList<>();
        XfaCursor cursor = new XfaCursor(defaultPageW, defaultPageH, controls, datasetValues);

        for (Element child : childElements(templateRoot)) {
            if ("subform".equals(localName(child))) {
                cursor.traverseSubform(child, 28f, 32f, defaultPageW - 56f, 0);
            }
        }

        int maxPage = controls.stream().mapToInt(ParsedControl::pageNumber).max().orElse(1);
        List<ParsedPage> finalPages = new ArrayList<>();
        for (int p = 1; p <= Math.max(maxPage, templatePages.size()); p++) {
            if (p <= templatePages.size()) {
                finalPages.add(templatePages.get(p - 1));
            } else {
                finalPages.add(new ParsedPage(p, defaultPageW, defaultPageH));
            }
        }
        return new XfaParseResult(finalPages, controls);
    }

    private static Map<String, String> readXfaPackets(PdfObject xfa) {
        Map<String, String> map = new LinkedHashMap<>();
        if (xfa instanceof PdfStream stream) {
            byte[] bytes = stream.getBytes(true);
            if (bytes != null && bytes.length > 0) {
                map.put("xdp:xdp", decodeXml(bytes));
            }
            return map;
        }
        if (xfa instanceof PdfArray array) {
            for (int i = 0; i + 1 < array.size(); i += 2) {
                PdfString nameObj = array.getAsString(i);
                PdfStream stream = array.getAsStream(i + 1);
                if (stream == null) {
                    continue;
                }
                String key = nameObj == null ? ("packet-" + (i / 2)) : nameObj.toUnicodeString().strip();
                byte[] bytes = stream.getBytes(true);
                if (bytes != null && bytes.length > 0) {
                    map.put(key.toLowerCase(Locale.ROOT), decodeXml(bytes));
                }
            }
        }
        return map;
    }

    private static Document parseXfaPacketDoc(String primaryXml, String fullXdpXml) {
        Document doc = tryParseSecureXml(primaryXml);
        if (doc != null) {
            return doc;
        }
        if (primaryXml != null && !primaryXml.isBlank()) {
            String wrapped = "<xdp:xdp xmlns:xdp=\"http://ns.adobe.com/xdp/\">"
                    + XML_DECL.matcher(primaryXml).replaceFirst("")
                    + "</xdp:xdp>";
            doc = tryParseSecureXml(wrapped);
            if (doc != null) {
                return doc;
            }
        }
        return tryParseSecureXml(fullXdpXml);
    }

    private static Map<String, String> readDatasetsValues(String datasetsXml, String fullXdpXml) {
        Map<String, String> values = new HashMap<>();
        Document doc = parseXfaPacketDoc(datasetsXml, fullXdpXml);
        if (doc == null) {
            return values;
        }
        Element dataEl = findElementByLocalName(doc.getDocumentElement(), "data");
        if (dataEl == null) {
            return values;
        }
        collectDatasetLeaves(dataEl, "", values, 0);
        return values;
    }

    private static void collectDatasetLeaves(Element el, String prefix, Map<String, String> values, int depth) {
        if (depth > MAX_XFA_DEPTH || values.size() > 5000) {
            return;
        }
        List<Element> children = childElements(el);
        String name = localName(el);
        String path = prefix.isEmpty() ? name : prefix + "." + name;
        if (children.isEmpty()) {
            String txt = el.getTextContent();
            if (txt != null && !txt.isBlank()) {
                values.putIfAbsent(name, txt.strip());
                values.putIfAbsent(path, txt.strip());
            }
            return;
        }
        for (Element child : children) {
            collectDatasetLeaves(child, path, values, depth + 1);
        }
    }

    private static List<ParsedPage> readXfaPageAreas(Element templateRoot) {
        List<ParsedPage> list = new ArrayList<>();
        List<Element> pageAreas = findAllElementsByLocalName(templateRoot, "pageArea");
        int idx = 1;
        for (Element area : pageAreas) {
            Element medium = firstChild(area, "medium");
            if (medium == null) {
                continue;
            }
            float shortSide = parseDimPt(medium.getAttribute("short"), 595f);
            float longSide = parseDimPt(medium.getAttribute("long"), 842f);
            boolean landscape = "landscape".equalsIgnoreCase(medium.getAttribute("orientation"));
            float w = landscape ? Math.max(shortSide, longSide) : Math.min(shortSide, longSide);
            float h = landscape ? Math.min(shortSide, longSide) : Math.max(shortSide, longSide);
            list.add(new ParsedPage(idx++, round1(w), round1(h)));
        }
        return list;
    }

    private static final class XfaCursor {
        private final float pageWidth;
        private final float pageHeight;
        private final List<ParsedControl> controls;
        private final Map<String, String> datasetValues;
        private int currentPage = 1;
        private int seq = 0;

        private XfaCursor(float pageWidth, float pageHeight, List<ParsedControl> controls,
                Map<String, String> datasetValues) {
            this.pageWidth = pageWidth;
            this.pageHeight = pageHeight;
            this.controls = controls;
            this.datasetValues = datasetValues;
        }

        private float traverseSubform(Element subform, float originX, float originY, float containerW, int depth) {
            if (depth > MAX_XFA_DEPTH || controls.size() >= MAX_CONTROLS) {
                return originY;
            }
            String layout = subform.getAttribute("layout");
            boolean positioned = layout == null || layout.isBlank() || "position".equalsIgnoreCase(layout);
            boolean rowMode = "row".equalsIgnoreCase(layout) || "lr-tb".equalsIgnoreCase(layout);
            float subX = originX + parseDimPt(subform.getAttribute("x"), 0f);
            float subY = originY + parseDimPt(subform.getAttribute("y"), 0f);
            float subW = parseDimPt(subform.getAttribute("w"), containerW);

            float flowX = subX;
            float flowY = subY;
            float rowMaxH = 0f;

            for (Element child : childElements(subform)) {
                if (controls.size() >= MAX_CONTROLS) {
                    break;
                }
                String tag = localName(child);
                switch (tag) {
                    case "subform" -> {
                        if (positioned) {
                            float nextY = traverseSubform(child, subX, subY, subW, depth + 1);
                            flowY = Math.max(flowY, nextY);
                        } else {
                            float nextY = traverseSubform(child, subX, flowY, subW, depth + 1);
                            flowY = nextY + 6f;
                        }
                    }
                    case "field" -> {
                        float w = clamp(parseDimPt(child.getAttribute("w"), rowMode ? Math.min(200f, subW / 2f) : 220f),
                                24f, pageWidth - 20f);
                        float h = clamp(parseDimPt(child.getAttribute("h"), 24f), 12f, pageHeight - 20f);
                        float x;
                        float y;
                        if (positioned && (hasAttr(child, "x") || hasAttr(child, "y"))) {
                            x = subX + parseDimPt(child.getAttribute("x"), 0f);
                            y = subY + parseDimPt(child.getAttribute("y"), 0f);
                        } else if (rowMode) {
                            if (flowX + w > subX + subW + 4f && flowX > subX) {
                                flowX = subX;
                                flowY += rowMaxH + 8f;
                                rowMaxH = 0f;
                            }
                            x = flowX;
                            y = flowY;
                            flowX += w + 10f;
                            rowMaxH = Math.max(rowMaxH, h);
                        } else {
                            x = subX;
                            y = flowY;
                            flowY += h + 8f;
                        }
                        addXfaField(child, x, y, w, h);
                    }
                    case "exclGroup" -> {
                        float w = clamp(parseDimPt(child.getAttribute("w"), 220f), 40f, pageWidth - 20f);
                        float h = clamp(parseDimPt(child.getAttribute("h"), 28f), 18f, pageHeight - 20f);
                        float x = positioned && hasAttr(child, "x") ? subX + parseDimPt(child.getAttribute("x"), 0f) : subX;
                        float y = positioned && hasAttr(child, "y") ? subY + parseDimPt(child.getAttribute("y"), 0f) : flowY;
                        if (!positioned) {
                            flowY += h + 8f;
                        }
                        addXfaExclGroup(child, x, y, w, h);
                    }
                    case "draw" -> {
                        float w = clamp(parseDimPt(child.getAttribute("w"), 220f), 16f, pageWidth - 20f);
                        float h = clamp(parseDimPt(child.getAttribute("h"), 20f), 4f, pageHeight - 20f);
                        float x;
                        float y;
                        if (positioned && (hasAttr(child, "x") || hasAttr(child, "y"))) {
                            x = subX + parseDimPt(child.getAttribute("x"), 0f);
                            y = subY + parseDimPt(child.getAttribute("y"), 0f);
                        } else if (rowMode) {
                            if (flowX + w > subX + subW + 4f && flowX > subX) {
                                flowX = subX;
                                flowY += rowMaxH + 8f;
                                rowMaxH = 0f;
                            }
                            x = flowX;
                            y = flowY;
                            flowX += w + 8f;
                            rowMaxH = Math.max(rowMaxH, h);
                        } else {
                            x = subX;
                            y = flowY;
                            flowY += h + 6f;
                        }
                        addXfaDraw(child, x, y, w, h);
                    }
                    default -> {
                    }
                }
            }
            return Math.max(flowY, flowY + rowMaxH);
        }

        private void addXfaField(Element field, float rawX, float rawY, float w, float h) {
            if ("hidden".equalsIgnoreCase(field.getAttribute("presence"))) {
                return;
            }
            String name = firstNonBlank(field.getAttribute("name"), "xfa_field_" + (seq + 1));
            String captionText = extractCaptionText(field);
            String label = firstNonBlank(captionText, name);

            Element ui = firstChild(field, "ui");
            ControlKind kind = detectXfaKind(ui, name, label, h);
            if (kind == null) {
                return;
            }

            Pos pos = placeWithinPage(rawX, rawY, w, h);
            LabelPosition labelPos = resolveCaptionPlacement(field, captionText, kind);
            float fontSize = extractXfaFontSize(field, 10.5f);
            boolean required = isXfaRequired(field);
            String access = field.getAttribute("access");
            boolean readOnly = "readOnly".equalsIgnoreCase(access) || "protected".equalsIgnoreCase(access);
            List<Option> options = kind == ControlKind.SELECT ? extractXfaOptions(field) : null;
            Object defaultVal = resolveXfaDefault(field, name, kind);

            controls.add(new ParsedControl(
                    "xfa-" + pos.page() + "-" + (++seq),
                    name,
                    label,
                    kind,
                    pos.page(),
                    round1(pos.x()),
                    round1(pos.y()),
                    round1(w),
                    round1(Math.max(kind == ControlKind.TEXTAREA ? Math.max(h, 52f) : h, 18f)),
                    defaultVal,
                    required,
                    readOnly,
                    extractXfaMaxLen(ui),
                    fontSize,
                    false,
                    TextAlign.LEFT,
                    labelPos,
                    labelPos == LabelPosition.LEFT ? Math.min(80f, round1(w * 0.35f)) : null,
                    options,
                    null,
                    kind == ControlKind.SIGNATURE ? "签章处" : null));
        }

        private void addXfaExclGroup(Element group, float rawX, float rawY, float w, float h) {
            String name = firstNonBlank(group.getAttribute("name"), "xfa_radio_" + (seq + 1));
            String caption = extractCaptionText(group);
            String label = firstNonBlank(caption, name);

            List<Option> options = new ArrayList<>();
            for (Element child : childElements(group)) {
                if (!"field".equals(localName(child))) {
                    continue;
                }
                String optLabel = firstNonBlank(extractCaptionText(child), child.getAttribute("name"),
                        "选项 " + (options.size() + 1));
                String optVal = firstNonBlank(extractXfaItemText(child), child.getAttribute("name"),
                        "opt_" + (options.size() + 1));
                options.add(new Option(optVal, optLabel));
            }
            if (options.isEmpty()) {
                return;
            }
            Pos pos = placeWithinPage(rawX, rawY, w, h);
            controls.add(new ParsedControl(
                    "xfa-" + pos.page() + "-" + (++seq),
                    name,
                    label,
                    ControlKind.RADIO,
                    pos.page(),
                    round1(pos.x()),
                    round1(pos.y()),
                    round1(Math.max(w, 160f)),
                    round1(Math.max(h, 24f)),
                    datasetValues.get(name),
                    isXfaRequired(group),
                    false,
                    null,
                    10f,
                    false,
                    TextAlign.LEFT,
                    caption.isEmpty() ? LabelPosition.NONE : LabelPosition.LEFT,
                    caption.isEmpty() ? null : 64f,
                    options,
                    "horizontal",
                    null));
        }

        private void addXfaDraw(Element draw, float rawX, float rawY, float w, float h) {
            Element value = firstChild(draw, "value");
            if (value == null) {
                return;
            }
            if (firstChild(value, "line") != null) {
                Pos pos = placeWithinPage(rawX, rawY, w, Math.max(h, 10f));
                controls.add(new ParsedControl(
                        "xfa-" + pos.page() + "-" + (++seq),
                        "divider_" + seq,
                        "分隔线",
                        ControlKind.DIVIDER,
                        pos.page(),
                        round1(pos.x()),
                        round1(pos.y()),
                        round1(Math.max(w, 60f)),
                        10f,
                        null,
                        false,
                        true,
                        null,
                        10f,
                        false,
                        TextAlign.LEFT,
                        LabelPosition.NONE,
                        null,
                        null,
                        null,
                        null));
                return;
            }
            Element textEl = firstChild(value, "text");
            if (textEl != null && textEl.getTextContent() != null) {
                String txt = textEl.getTextContent().trim();
                if (txt.isEmpty() || txt.length() > 80) {
                    return;
                }
                float fontSize = extractXfaFontSize(draw, 11f);
                boolean bold = isXfaBold(draw) || fontSize >= 14f;
                Pos pos = placeWithinPage(rawX, rawY, Math.max(w, txt.length() * fontSize * 0.7f), Math.max(h, 18f));
                controls.add(new ParsedControl(
                        "xfa-" + pos.page() + "-" + (++seq),
                        "label_" + seq,
                        txt,
                        ControlKind.LABEL,
                        pos.page(),
                        round1(pos.x()),
                        round1(pos.y()),
                        round1(Math.max(w, 120f)),
                        round1(Math.max(h, fontSize + 6f)),
                        txt,
                        false,
                        true,
                        null,
                        fontSize,
                        bold,
                        fontSize >= 15f ? TextAlign.CENTER : TextAlign.LEFT,
                        LabelPosition.NONE,
                        null,
                        null,
                        null,
                        null));
            }
        }

        private Pos placeWithinPage(float rawX, float rawY, float w, float h) {
            float y = rawY;
            if (y + h > pageHeight - 16f && rawY > pageHeight * 0.85f) {
                currentPage += 1;
                y = 32f;
            }
            float x = clamp(rawX, 0f, Math.max(0f, pageWidth - w));
            y = clamp(y, 0f, Math.max(0f, pageHeight - h));
            return new Pos(currentPage, x, y);
        }

        private record Pos(int page, float x, float y) {
        }

        private Object resolveXfaDefault(Element field, String name, ControlKind kind) {
            String dsVal = datasetValues.get(name);
            if (dsVal != null) {
                if (kind == ControlKind.CHECKBOX) {
                    return "1".equals(dsVal) || "true".equalsIgnoreCase(dsVal) || "yes".equalsIgnoreCase(dsVal);
                }
                return dsVal;
            }
            Element valueEl = firstChild(field, "value");
            if (valueEl != null) {
                for (Element child : childElements(valueEl)) {
                    String txt = child.getTextContent();
                    if (txt != null && !txt.isBlank()) {
                        if (kind == ControlKind.CHECKBOX) {
                            String trimmed = txt.trim();
                            return "1".equals(trimmed) || "true".equalsIgnoreCase(trimmed);
                        }
                        return txt.trim();
                    }
                }
            }
            return kind == ControlKind.CHECKBOX ? Boolean.FALSE : null;
        }
    }

    private static ControlKind detectXfaKind(Element ui, String name, String label, float h) {
        if (ui == null) {
            return h >= 44f ? ControlKind.TEXTAREA : ControlKind.TEXT;
        }
        if (firstChild(ui, "button") != null) {
            return null;
        }
        if (firstChild(ui, "signature") != null) {
            return ControlKind.SIGNATURE;
        }
        if (firstChild(ui, "checkButton") != null) {
            return ControlKind.CHECKBOX;
        }
        if (firstChild(ui, "choiceList") != null) {
            return ControlKind.SELECT;
        }
        if (firstChild(ui, "dateTimeEdit") != null) {
            return ControlKind.DATE;
        }
        Element textEdit = firstChild(ui, "textEdit");
        if (textEdit != null) {
            if ("1".equals(textEdit.getAttribute("multiLine")) || h >= 44f) {
                return ControlKind.TEXTAREA;
            }
            return looksLikeDate(name, label) ? ControlKind.DATE : ControlKind.TEXT;
        }
        if (firstChild(ui, "numericEdit") != null) {
            return ControlKind.TEXT;
        }
        return h >= 44f ? ControlKind.TEXTAREA : ControlKind.TEXT;
    }

    private static LabelPosition resolveCaptionPlacement(Element field, String captionText, ControlKind kind) {
        if (captionText.isEmpty() || kind == ControlKind.CHECKBOX) {
            return LabelPosition.NONE;
        }
        Element caption = firstChild(field, "caption");
        String placement = caption == null ? "" : caption.getAttribute("placement");
        if ("top".equalsIgnoreCase(placement)) {
            return LabelPosition.TOP;
        }
        if ("none".equalsIgnoreCase(placement)) {
            return LabelPosition.NONE;
        }
        return LabelPosition.LEFT;
    }

    private static String extractCaptionText(Element field) {
        Element caption = firstChild(field, "caption");
        if (caption == null) {
            return "";
        }
        Element value = firstChild(caption, "value");
        if (value == null) {
            return "";
        }
        Element text = firstChild(value, "text");
        if (text == null || text.getTextContent() == null) {
            return "";
        }
        return cleanLabel(text.getTextContent());
    }

    private static String extractXfaItemText(Element field) {
        Element items = firstChild(field, "items");
        if (items == null) {
            return "";
        }
        List<Element> children = childElements(items);
        if (children.isEmpty()) {
            return "";
        }
        String raw = children.getFirst().getTextContent();
        return raw == null ? "" : raw.trim();
    }

    private static List<Option> extractXfaOptions(Element field) {
        List<Element> itemGroups = new ArrayList<>();
        for (Element child : childElements(field)) {
            if ("items".equals(localName(child))) {
                itemGroups.add(child);
            }
        }
        if (itemGroups.isEmpty()) {
            return List.of();
        }
        List<String> labels = readItemsChildren(itemGroups.getFirst());
        List<String> values = itemGroups.size() > 1 ? readItemsChildren(itemGroups.get(1)) : labels;
        List<Option> result = new ArrayList<>();
        for (int i = 0; i < labels.size() && result.size() < 50; i++) {
            String l = labels.get(i);
            String v = i < values.size() ? values.get(i) : l;
            if (!l.isEmpty() || !v.isEmpty()) {
                result.add(new Option(v.isEmpty() ? l : v, l.isEmpty() ? v : l));
            }
        }
        return result;
    }

    private static List<String> readItemsChildren(Element items) {
        List<String> list = new ArrayList<>();
        for (Element child : childElements(items)) {
            String t = child.getTextContent();
            list.add(t == null ? "" : t.trim());
        }
        return list;
    }

    private static float extractXfaFontSize(Element el, float fallback) {
        Element font = firstChild(el, "font");
        if (font == null) {
            return fallback;
        }
        return clamp(parseDimPt(font.getAttribute("size"), fallback), 6f, 40f);
    }

    private static boolean isXfaBold(Element el) {
        Element font = firstChild(el, "font");
        return font != null && "bold".equalsIgnoreCase(font.getAttribute("weight"));
    }

    private static boolean isXfaRequired(Element el) {
        Element validate = firstChild(el, "validate");
        return validate != null && "error".equalsIgnoreCase(validate.getAttribute("nullTest"));
    }

    private static Integer extractXfaMaxLen(Element ui) {
        if (ui == null) {
            return null;
        }
        Element textEdit = firstChild(ui, "textEdit");
        if (textEdit == null) {
            return null;
        }
        String raw = textEdit.getAttribute("maxChars");
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            int val = Integer.parseInt(raw.trim());
            return val > 0 ? Math.min(val, 4096) : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    // ==================== 策略 3：纯图形/矢量表格/文字版面智能拆解 ====================

    private static List<ParsedControl> parseVisualLayout(PdfDocument document, List<ParsedPage> pages) {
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

            PageGeometryCollector collector = new PageGeometryCollector(crop);
            new PdfCanvasProcessor(collector).processPageContent(page);

            List<TextSpan> spans = mergeSpansIntoLines(collector.spans);
            List<Box> occupied = new ArrayList<>();
            List<ParsedControl> pageControls = new ArrayList<>();

            // 1. 识别复选框/单选组（矢量小方框或 □/☐ 字符）
            detectCheckAndRadioControls(pageNumber, pageW, pageH, spans, collector.checkSquares, occupied, pageControls,
                    seq);

            // 2. 识别矢量表格单元格（空白填写格 + 邻格/格内标签）
            detectTableCells(pageNumber, pageW, pageH, spans, collector.hLines, collector.vLines, occupied,
                    pageControls, seq);

            // 3. 识别下划线填空项
            detectUnderlineFields(pageNumber, pageW, pageH, spans, collector.hLines, occupied, pageControls, seq);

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
        return all;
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
                        caption));
            }
        }
    }

    private static void detectTableCells(int pageNumber, float pageW, float pageH, List<TextSpan> spans,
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
                        kind == ControlKind.SIGNATURE ? "签章处" : null));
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
                            kind == ControlKind.SIGNATURE ? "签章处" : null));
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
                            kind == ControlKind.SIGNATURE ? "签章处" : null));
                }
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
                    kind == ControlKind.SIGNATURE ? "签章处" : null));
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
                    round1(span.fontSize()),
                    span.bold() || span.fontSize() >= 14f,
                    centered ? TextAlign.CENTER : TextAlign.LEFT,
                    LabelPosition.NONE,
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
                    kind == ControlKind.SIGNATURE ? "签章处" : null));
        }
    }

    // ==================== 几何采集与辅助方法 ====================

    private record HLine(float y, float x1, float x2) {
    }

    private record VLine(float x, float y1, float y2) {
    }

    private record Box(float x, float y, float width, float height) {
    }

    private record TextSpan(String text, float x, float y, float width, float height, float fontSize, boolean bold) {
        float right() {
            return x + width;
        }

        Box box() {
            return new Box(x, y, width, height);
        }
    }

    private record CheckCandidate(Box box, String optionText, boolean checked) {
    }

    private record TableCell(int r1, int r2, int c1, int c2, Box box, List<TextSpan> inside, String text) {
    }

    private static final class PageGeometryCollector implements IEventListener {
        private static final Set<EventType> SUPPORTED = EnumSet.of(EventType.RENDER_TEXT, EventType.RENDER_PATH);
        private final Rectangle cropBox;
        private final List<TextSpan> spans = new ArrayList<>();
        private final List<HLine> hLines = new ArrayList<>();
        private final List<VLine> vLines = new ArrayList<>();
        private final List<Box> checkSquares = new ArrayList<>();

        private PageGeometryCollector(Rectangle cropBox) {
            this.cropBox = cropBox;
        }

        @Override
        public Set<EventType> getSupportedEvents() {
            return SUPPORTED;
        }

        @Override
        public void eventOccurred(IEventData data, EventType type) {
            if (type == EventType.RENDER_TEXT && data instanceof TextRenderInfo textInfo) {
                collectText(textInfo);
            } else if (type == EventType.RENDER_PATH && data instanceof PathRenderInfo pathInfo) {
                collectPath(pathInfo);
            }
        }

        private void collectText(TextRenderInfo info) {
            String text = info.getText();
            if (text == null || text.isBlank()) {
                return;
            }
            LineSegment ascent = info.getAscentLine();
            LineSegment descent = info.getDescentLine();
            LineSegment baseline = info.getBaseline();
            if (baseline == null) {
                return;
            }
            Rectangle baseBox = baseline.getBoundingRectangle();
            Rectangle ascBox = ascent == null ? baseBox : ascent.getBoundingRectangle();
            Rectangle descBox = descent == null ? baseBox : descent.getBoundingRectangle();
            float minX = Math.min(baseBox.getX(), Math.min(ascBox.getX(), descBox.getX()));
            float maxX = Math.max(baseBox.getRight(), Math.max(ascBox.getRight(), descBox.getRight()));
            float minY = Math.min(baseBox.getY(), Math.min(ascBox.getY(), descBox.getY()));
            float maxY = Math.max(baseBox.getTop(), Math.max(ascBox.getTop(), descBox.getTop()));

            float x = minX - cropBox.getX();
            float y = cropBox.getTop() - maxY;
            float w = Math.max(2f, maxX - minX);
            float h = Math.max(6f, maxY - minY);
            float fontSize = safeFontSize(info);
            boolean bold = isBoldText(info);
            spans.add(new TextSpan(text, x, y, w, h, fontSize, bold));
        }

        private void collectPath(PathRenderInfo info) {
            int op = info.getOperation();
            if (op == PathRenderInfo.NO_OP || info.getPath() == null || info.getPath().isEmpty()) {
                return;
            }
            boolean stroked = (op & PathRenderInfo.STROKE) != 0;
            boolean filled = (op & PathRenderInfo.FILL) != 0;
            if (!stroked && !filled) {
                return;
            }

            com.itextpdf.kernel.geom.Path copy = new com.itextpdf.kernel.geom.Path(info.getPath());
            copy.replaceCloseWithLine();
            Matrix ctm = info.getCtm();

            for (Subpath subpath : copy.getSubpaths()) {
                List<Point> vertices = new ArrayList<>();
                boolean straightOnly = true;
                for (IShape seg : subpath.getSegments()) {
                    if (!(seg instanceof Line)) {
                        straightOnly = false;
                    }
                    for (Point pt : seg.getBasePoints()) {
                        Vector v = new Vector((float) pt.getX(), (float) pt.getY(), 1f).cross(ctm);
                        float px = v.get(Vector.I1) - cropBox.getX();
                        float py = cropBox.getTop() - v.get(Vector.I2);
                        if (Float.isFinite(px) && Float.isFinite(py)) {
                            vertices.add(new Point(px, py));
                        }
                    }
                }
                if (vertices.size() < 2) {
                    continue;
                }

                // 提取单条水平/垂直线段
                for (int i = 0; i < subpath.getSegments().size(); i++) {
                    IShape seg = subpath.getSegments().get(i);
                    if (!(seg instanceof Line)) {
                        continue;
                    }
                    List<Point> pts = seg.getBasePoints();
                    if (pts.size() != 2) {
                        continue;
                    }
                    Vector v1 = new Vector((float) pts.get(0).getX(), (float) pts.get(0).getY(), 1f).cross(ctm);
                    Vector v2 = new Vector((float) pts.get(1).getX(), (float) pts.get(1).getY(), 1f).cross(ctm);
                    float x1 = v1.get(Vector.I1) - cropBox.getX();
                    float y1 = cropBox.getTop() - v1.get(Vector.I2);
                    float x2 = v2.get(Vector.I1) - cropBox.getX();
                    float y2 = cropBox.getTop() - v2.get(Vector.I2);
                    if (stroked) {
                        if (Math.abs(y2 - y1) <= 1.2f && Math.abs(x2 - x1) >= 16f) {
                            hLines.add(new HLine((y1 + y2) / 2f, Math.min(x1, x2), Math.max(x1, x2)));
                        } else if (Math.abs(x2 - x1) <= 1.2f && Math.abs(y2 - y1) >= 10f) {
                            vLines.add(new VLine((x1 + x2) / 2f, Math.min(y1, y2), Math.max(y1, y2)));
                        }
                    }
                }

                // 计算子路径包围盒，识别极细填充矩形（作为表格线）以及小方框（作为复选框）
                if (!straightOnly) {
                    continue;
                }
                float minX = Float.POSITIVE_INFINITY;
                float minY = Float.POSITIVE_INFINITY;
                float maxX = Float.NEGATIVE_INFINITY;
                float maxY = Float.NEGATIVE_INFINITY;
                for (Point pt : vertices) {
                    minX = Math.min(minX, (float) pt.getX());
                    minY = Math.min(minY, (float) pt.getY());
                    maxX = Math.max(maxX, (float) pt.getX());
                    maxY = Math.max(maxY, (float) pt.getY());
                }
                float w = maxX - minX;
                float h = maxY - minY;
                if (filled && w >= 16f && h > 0f && h <= 3.0f) {
                    hLines.add(new HLine((minY + maxY) / 2f, minX, maxX));
                } else if (filled && h >= 10f && w > 0f && w <= 3.0f) {
                    vLines.add(new VLine((minX + maxX) / 2f, minY, maxY));
                } else if (stroked && subpath.isClosed() && w >= 7f && w <= 17f && h >= 7f && h <= 17f
                        && Math.abs(w - h) <= 4f) {
                    checkSquares.add(new Box(minX, minY, w, h));
                }
            }
        }
    }

    private static List<TextSpan> mergeSpansIntoLines(List<TextSpan> raw) {
        if (raw.isEmpty()) {
            return List.of();
        }
        List<TextSpan> sorted = new ArrayList<>(raw);
        sorted.sort(Comparator.comparingDouble(TextSpan::y).thenComparingDouble(TextSpan::x));

        List<TextSpan> merged = new ArrayList<>();
        TextSpan current = sorted.getFirst();
        for (int i = 1; i < sorted.size(); i++) {
            TextSpan next = sorted.get(i);
            boolean sameLine = Math.abs(next.y() - current.y()) <= Math.max(4f, current.fontSize() * 0.45f);
            float gap = next.x() - current.right();
            if (sameLine && gap >= -2f && gap <= Math.max(8f, current.fontSize() * 0.85f)) {
                String joiner = gap > current.fontSize() * 0.25f && !current.text().endsWith(" ")
                        && !next.text().startsWith(" ") ? " " : "";
                float right = Math.max(current.right(), next.right());
                current = new TextSpan(
                        current.text() + joiner + next.text(),
                        current.x(),
                        Math.min(current.y(), next.y()),
                        right - current.x(),
                        Math.max(current.height(), next.height()),
                        Math.max(current.fontSize(), next.fontSize()),
                        current.bold() || next.bold());
            } else {
                merged.add(current);
                current = next;
            }
        }
        merged.add(current);
        return merged;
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

    private static List<TextSpan> spansInside(List<TextSpan> spans, Box box) {
        List<TextSpan> inside = new ArrayList<>();
        for (TextSpan span : spans) {
            float cx = span.x() + span.width() / 2f;
            float cy = span.y() + span.height() / 2f;
            if (cx >= box.x() - 2f && cx <= box.x() + box.width() + 2f
                    && cy >= box.y() - 2f && cy <= box.y() + box.height() + 2f) {
                inside.add(span);
            }
        }
        return inside;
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

    private static List<TextSpan> extractSimpleTextSpans(PdfPage page) {
        PageGeometryCollector collector = new PageGeometryCollector(page.getCropBox());
        new PdfCanvasProcessor(collector).processPageContent(page);
        return mergeSpansIntoLines(collector.spans);
    }

    private static String findNearbyLabel(List<TextSpan> spans, Box box) {
        String best = "";
        float bestScore = Float.POSITIVE_INFINITY;
        for (TextSpan span : spans) {
            String candidate = cleanLabel(span.text());
            if (candidate.isEmpty() || candidate.length() > 24) {
                continue;
            }
            float verticalDiff = Math.abs(span.y() - (box.y() + box.height() * 0.3f));
            float horizontalGap = box.x() - span.right();
            if (verticalDiff <= Math.max(14f, box.height() * 0.6f) && horizontalGap >= -4f && horizontalGap <= 90f) {
                float score = horizontalGap + verticalDiff * 2f;
                if (score < bestScore) {
                    bestScore = score;
                    best = candidate;
                }
            }
            float aboveGap = box.y() - (span.y() + span.height());
            float alignDiff = Math.abs(span.x() - box.x());
            if (aboveGap >= -2f && aboveGap <= 22f && alignDiff <= 36f) {
                float score = Math.max(0f, aboveGap) + alignDiff * 1.5f + 10f;
                if (score < bestScore) {
                    bestScore = score;
                    best = candidate;
                }
            }
        }
        return best;
    }

    private static boolean isOccupied(Box candidate, List<Box> occupied) {
        float cArea = candidate.width() * candidate.height();
        if (cArea <= 0) {
            return true;
        }
        for (Box other : occupied) {
            float ix1 = Math.max(candidate.x(), other.x());
            float iy1 = Math.max(candidate.y(), other.y());
            float ix2 = Math.min(candidate.x() + candidate.width(), other.x() + other.width());
            float iy2 = Math.min(candidate.y() + candidate.height(), other.y() + other.height());
            if (ix2 > ix1 && iy2 > iy1) {
                float inter = (ix2 - ix1) * (iy2 - iy1);
                float oArea = other.width() * other.height();
                if (inter / Math.min(cArea, oArea) >= 0.35f) {
                    return true;
                }
            }
        }
        return false;
    }

    private static ControlKind inferVisualControlKind(String label, float height) {
        String lower = label.toLowerCase(Locale.ROOT);
        if (lower.contains("签章") || lower.contains("签字") || lower.contains("盖章") || lower.contains("签名")
                || lower.contains("sign")) {
            return ControlKind.SIGNATURE;
        }
        if (lower.contains("日期") || lower.contains("时间") || lower.contains("年") && lower.contains("月")
                || lower.contains("date")) {
            return ControlKind.DATE;
        }
        if (height >= 44f || lower.contains("备注") || lower.contains("说明") || lower.contains("意见")
                || lower.contains("原因") || lower.contains("描述") || lower.contains("详情")) {
            return ControlKind.TEXTAREA;
        }
        return ControlKind.TEXT;
    }

    private static boolean looksLikeDate(String name, String label) {
        String hint = (name + " " + label).toLowerCase(Locale.ROOT);
        return hint.contains("date") || hint.contains("日期") || hint.contains("时间");
    }

    private static Box toTopLeftBox(Rectangle cropBox, PdfArray rect) {
        if (cropBox == null || rect == null || rect.size() != 4) {
            return null;
        }
        var n0 = rect.getAsNumber(0);
        var n1 = rect.getAsNumber(1);
        var n2 = rect.getAsNumber(2);
        var n3 = rect.getAsNumber(3);
        if (n0 == null || n1 == null || n2 == null || n3 == null) {
            return null;
        }
        float left = Math.min(n0.floatValue(), n2.floatValue()) - cropBox.getX();
        float bottom = Math.min(n1.floatValue(), n3.floatValue());
        float right = Math.max(n0.floatValue(), n2.floatValue()) - cropBox.getX();
        float top = Math.max(n1.floatValue(), n3.floatValue());
        float y = cropBox.getTop() - top;
        return new Box(
                round1(Math.max(0f, left)),
                round1(Math.max(0f, y)),
                round1(Math.max(8f, right - left)),
                round1(Math.max(8f, top - bottom)));
    }

    private static float safeFontSize(TextRenderInfo info) {
        try {
            float size = info.getFontSize();
            return Float.isFinite(size) && size > 0 ? size : 10.5f;
        } catch (RuntimeException ignored) {
            return 10.5f;
        }
    }

    private static boolean isBoldText(TextRenderInfo info) {
        try {
            if (info.getTextRenderMode() == 2) {
                return true;
            }
            PdfFont font = info.getFont();
            if (font != null && font.getFontProgram() != null && font.getFontProgram().getFontNames() != null) {
                String name = font.getFontProgram().getFontNames().getFontName();
                if (name != null) {
                    String lower = name.toLowerCase(Locale.ROOT);
                    return lower.contains("bold") || lower.contains("heavy") || lower.contains("black")
                            || lower.contains("simhei");
                }
            }
        } catch (RuntimeException ignored) {
            return false;
        }
        return false;
    }

    private static Document tryParseSecureXml(String xml) {
        if (xml == null || xml.isBlank()) {
            return null;
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(null);
            return builder.parse(new InputSource(new StringReader(xml)));
        } catch (ParserConfigurationException | SAXException | IOException | IllegalArgumentException e) {
            return null;
        }
    }

    private static String decodeXml(byte[] bytes) {
        int offset = 0;
        Charset charset = StandardCharsets.UTF_8;
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            offset = 3;
        } else if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) {
            offset = 2;
            charset = StandardCharsets.UTF_16BE;
        } else if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) {
            offset = 2;
            charset = StandardCharsets.UTF_16LE;
        }
        return new String(bytes, offset, bytes.length - offset, charset);
    }

    private static List<Element> childElements(Element parent) {
        List<Element> list = new ArrayList<>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e) {
                list.add(e);
            }
        }
        return list;
    }

    private static Element firstChild(Element parent, String local) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && local.equals(localName(e))) {
                return e;
            }
        }
        return null;
    }

    private static Element findElementByLocalName(Element root, String target) {
        if (root == null) {
            return null;
        }
        if (target.equals(localName(root))) {
            return root;
        }
        for (Element child : childElements(root)) {
            Element found = findElementByLocalName(child, target);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static List<Element> findAllElementsByLocalName(Element root, String target) {
        List<Element> list = new ArrayList<>();
        collectElementsByLocalName(root, target, list, 0);
        return list;
    }

    private static void collectElementsByLocalName(Element el, String target, List<Element> out, int depth) {
        if (el == null || depth > MAX_XFA_DEPTH) {
            return;
        }
        if (target.equals(localName(el))) {
            out.add(el);
        }
        for (Element child : childElements(el)) {
            collectElementsByLocalName(child, target, out, depth + 1);
        }
    }

    private static String localName(Element el) {
        String local = el.getLocalName();
        if (local != null && !local.isEmpty()) {
            return local;
        }
        String raw = el.getNodeName();
        int idx = raw.indexOf(':');
        return idx >= 0 && idx + 1 < raw.length() ? raw.substring(idx + 1) : raw;
    }

    private static float parseDimPt(String raw, float fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        Matcher m = DIM_PATTERN.matcher(raw);
        if (!m.matches()) {
            return fallback;
        }
        try {
            float val = Float.parseFloat(m.group(1));
            String unit = m.group(2) == null ? "pt" : m.group(2).toLowerCase(Locale.ROOT);
            return switch (unit) {
                case "in" -> val * 72f;
                case "mm" -> val * (72f / 25.4f);
                case "cm" -> val * (72f / 2.54f);
                default -> val;
            };
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static boolean hasAttr(Element el, String attr) {
        String val = el.getAttribute(attr);
        return val != null && !val.isBlank();
    }

    private static String cleanLabel(String raw) {
        if (raw == null) {
            return "";
        }
        return TRAILING_COLON.matcher(raw).replaceAll("").trim();
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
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

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static float round1(float val) {
        return Math.round(val * 10f) / 10f;
    }

    private static long elapsedMs(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000L;
    }
}
