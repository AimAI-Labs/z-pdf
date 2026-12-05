package io.github.aimailabs.zpdf.composer;

import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.round1;
import static io.github.aimailabs.zpdf.composer.XfaTemplateXml.MAX_XFA_DEPTH;
import static io.github.aimailabs.zpdf.composer.XfaTemplateXml.childElements;
import static io.github.aimailabs.zpdf.composer.XfaTemplateXml.decodeXml;
import static io.github.aimailabs.zpdf.composer.XfaTemplateXml.findAllElementsByLocalName;
import static io.github.aimailabs.zpdf.composer.XfaTemplateXml.findElementByLocalName;
import static io.github.aimailabs.zpdf.composer.XfaTemplateXml.firstChild;
import static io.github.aimailabs.zpdf.composer.XfaTemplateXml.localName;
import static io.github.aimailabs.zpdf.composer.XfaTemplateXml.parseDimPt;
import static io.github.aimailabs.zpdf.composer.XfaTemplateXml.tryParseSecureXml;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfObject;
import com.itextpdf.kernel.pdf.PdfStream;
import com.itextpdf.kernel.pdf.PdfString;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParsedControl;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParsedPage;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

final class XfaTemplateStrategy implements TemplateParsingStrategy {
    @Override
    public Result parse(PdfDocument document, List<ParsedPage> pdfPages) {
        var catalog = document.getCatalog().getPdfObject();
        var form = catalog.getAsDictionary(PdfName.AcroForm);
        PdfObject xfaObj = form == null ? null : form.get(PdfName.XFA);
        if (xfaObj == null) {
            return new Result(List.of(), List.of());
        }

        Map<String, String> packets = readXfaPackets(xfaObj);
        Document templateDoc = parseXfaPacketDoc(packets.get("template"), packets.get("xdp:xdp"));
        if (templateDoc == null) {
            return new Result(List.of(), List.of());
        }

        Element templateRoot = findElementByLocalName(templateDoc.getDocumentElement(), "template");
        if (templateRoot == null) {
            return new Result(List.of(), List.of());
        }

        Map<String, String> datasetValues = readDatasetsValues(packets.get("datasets"), packets.get("xdp:xdp"));
        List<ParsedPage> templatePages = readXfaPageAreas(templateRoot);
        float defaultPageW = !templatePages.isEmpty() ? templatePages.getFirst().width()
                : (!pdfPages.isEmpty() ? pdfPages.getFirst().width() : 595f);
        float defaultPageH = !templatePages.isEmpty() ? templatePages.getFirst().height()
                : (!pdfPages.isEmpty() ? pdfPages.getFirst().height() : 842f);

        List<ParsedControl> controls = new ArrayList<>();
        var cursor = new XfaTemplateLayout(defaultPageW, defaultPageH, controls, datasetValues);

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
        return new Result(finalPages, controls);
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
                    + XfaTemplateXml.stripDeclaration(primaryXml)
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
}
