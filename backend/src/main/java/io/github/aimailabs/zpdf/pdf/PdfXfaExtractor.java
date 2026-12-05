package io.github.aimailabs.zpdf.pdf;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfObject;
import com.itextpdf.kernel.pdf.PdfStream;
import com.itextpdf.kernel.pdf.PdfString;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/**
 * 从 PDF /AcroForm/XFA 原始流中安全提取业务数据 XML 与分包内容（无状态只读）。
 */
@Component
public class PdfXfaExtractor {
    private static final int MAX_ENTRIES = 10_000;
    private static final int MAX_TEMPLATE_FIELDS = 2_000;
    private static final int MAX_DEPTH = 64;
    private static final int MAX_XML_CHARS = 1_500_000;
    private static final String XFA_DATA_NS = "http://www.xfa.org/schema/xfa-data/1.0/";
    private static final String XDP_NS = "http://ns.adobe.com/xdp/";
    private static final Pattern XML_DECLARATION = Pattern.compile("^\\s*<\\?xml\\b[^>]*\\?>\\s*", Pattern.CASE_INSENSITIVE);
    private static final Set<String> TEMPLATE_CONTAINERS = Set.of(
            "subform", "subformset", "pageset", "pagearea", "area", "exclgroup", "field");
    private static final Set<String> NON_EDITABLE_UI = Set.of(
            "signature", "button", "imageedit", "barcode");
    private static final Set<String> NON_EDITABLE_VALUES = Set.of(
            "exdata", "image", "arc", "line", "rectangle");

    private final PdfInspection inspection;

    public PdfXfaExtractor(PdfInspection inspection) {
        this.inspection = inspection;
    }

    public ExtractedXfa extract(Path path) {
        return inspection.read(path, (document, checkDeadline) -> {
            var catalog = document.getCatalog().getPdfObject();
            var form = catalog.getAsDictionary(PdfName.AcroForm);
            PdfObject xfa = form == null ? null : form.get(PdfName.XFA);
            if (xfa == null) {
                return emptyResult();
            }

            List<RawPacket> rawPackets = readPackets(xfa, checkDeadline);
            if (rawPackets.isEmpty()) {
                return emptyResult();
            }

            List<XfaPacket> packets = new ArrayList<>(rawPackets.size());
            for (RawPacket packet : rawPackets) {
                var truncated = truncateText(packet.text(), MAX_XML_CHARS);
                packets.add(new XfaPacket(packet.name(), packet.bytes().length, truncated.text(), truncated.truncated()));
            }

            TemplateExtraction templateInfo = extractTemplateInfo(rawPackets, checkDeadline);

            Document dom = parseXfaDom(rawPackets, xfa instanceof PdfArray);
            if (dom == null) {
                RawPacket datasets = findPacket(rawPackets, "datasets");
                if (datasets != null) {
                    var fallback = truncateText(datasets.text(), MAX_XML_CHARS);
                    return new ExtractedXfa(true, "datasets", fallback.text(), fallback.truncated(),
                            List.of(), false, List.copyOf(packets),
                            templateInfo.editable(), templateInfo.fields(), templateInfo.truncated());
                }
                return new ExtractedXfa(true, null, null, false, List.of(), false, List.copyOf(packets),
                        templateInfo.editable(), templateInfo.fields(), templateInfo.truncated());
            }

            Element dataElement = findDataElement(dom);
            if (dataElement == null) {
                RawPacket datasets = findPacket(rawPackets, "datasets");
                if (datasets != null) {
                    var fallback = truncateText(datasets.text(), MAX_XML_CHARS);
                    return new ExtractedXfa(true, "datasets", fallback.text(), fallback.truncated(),
                            List.of(), false, List.copyOf(packets),
                            templateInfo.editable(), templateInfo.fields(), templateInfo.truncated());
                }
                return new ExtractedXfa(true, null, null, false, List.of(), false, List.copyOf(packets),
                        templateInfo.editable(), templateInfo.fields(), templateInfo.truncated());
            }

            List<Element> dataChildren = childElements(dataElement);
            Element serializeTarget = dataChildren.size() == 1 ? dataChildren.getFirst() : dataElement;
            String dataRoot = dataChildren.size() == 1 ? tagName(dataChildren.getFirst()) : "data";

            String serialized = serializeElement(serializeTarget);
            var dataXml = serialized == null
                    ? new TruncatedText(null, false)
                    : truncateText(serialized, MAX_XML_CHARS);

            List<XfaEntry> entries = new ArrayList<>();
            boolean[] entriesTruncated = { false };
            if (!dataChildren.isEmpty()) {
                collectSiblings(dataChildren, "", 1, entries, entriesTruncated, checkDeadline);
            }

            return new ExtractedXfa(
                    true,
                    dataRoot,
                    dataXml.text(),
                    dataXml.truncated(),
                    List.copyOf(entries),
                    entriesTruncated[0],
                    List.copyOf(packets),
                    templateInfo.editable(),
                    templateInfo.fields(),
                    templateInfo.truncated());
        });
    }

    private static ExtractedXfa emptyResult() {
        return new ExtractedXfa(false, null, null, false, List.of(), false, List.of(), false, List.of(), false);
    }

    private static List<RawPacket> readPackets(PdfObject xfa, Runnable checkDeadline) {
        List<RawPacket> packets = new ArrayList<>();
        if (xfa instanceof PdfStream stream) {
            checkDeadline.run();
            byte[] bytes = safeStreamBytes(stream);
            if (bytes.length > 0) {
                packets.add(new RawPacket("xdp:xdp", bytes, decodeXml(bytes)));
            }
            return packets;
        }
        if (xfa instanceof PdfArray array) {
            for (int index = 0; index + 1 < array.size(); index += 2) {
                checkDeadline.run();
                PdfString nameObject = array.getAsString(index);
                PdfStream stream = array.getAsStream(index + 1);
                if (stream == null) {
                    continue;
                }
                String name = nameObject == null ? "" : nameObject.toUnicodeString().strip();
                if (name.isEmpty()) {
                    name = "packet-" + (index / 2);
                }
                byte[] bytes = safeStreamBytes(stream);
                packets.add(new RawPacket(name, bytes, decodeXml(bytes)));
            }
        }
        return packets;
    }

    private static byte[] safeStreamBytes(PdfStream stream) {
        byte[] decoded = stream.getBytes(true);
        return decoded == null ? new byte[0] : decoded;
    }

    static String decodeXml(byte[] bytes) {
        if (bytes.length == 0) {
            return "";
        }
        int offset = 0;
        Charset charset = StandardCharsets.UTF_8;
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            offset = 3;
            charset = StandardCharsets.UTF_8;
        } else if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) {
            offset = 2;
            charset = StandardCharsets.UTF_16BE;
        } else if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) {
            offset = 2;
            charset = StandardCharsets.UTF_16LE;
        }
        return new String(bytes, offset, bytes.length - offset, charset);
    }

    private static RawPacket findPacket(List<RawPacket> packets, String targetName) {
        for (RawPacket packet : packets) {
            if (targetName.equalsIgnoreCase(packet.name())) {
                return packet;
            }
        }
        return null;
    }

    private static Document parseXfaDom(List<RawPacket> packets, boolean isArray) {
        RawPacket datasets = findPacket(packets, "datasets");
        if (datasets != null) {
            Document parsed = tryParseXml(datasets.text());
            if (parsed != null) {
                return parsed;
            }
            String wrapped = "<xdp:xdp xmlns:xdp=\"" + XDP_NS + "\" xmlns:xfa=\"" + XFA_DATA_NS + "\">\n"
                    + stripXmlDeclaration(datasets.text())
                    + "\n</xdp:xdp>";
            parsed = tryParseXml(wrapped);
            if (parsed != null) {
                return parsed;
            }
        }

        RawPacket xdp = findPacket(packets, "xdp:xdp");
        if (xdp != null) {
            Document parsed = tryParseXml(xdp.text());
            if (parsed != null) {
                return parsed;
            }
        }

        if (isArray && !packets.isEmpty()) {
            StringBuilder combined = new StringBuilder();
            for (RawPacket packet : packets) {
                String part = combined.isEmpty() ? packet.text() : stripXmlDeclaration(packet.text());
                if (!part.isBlank()) {
                    if (!combined.isEmpty()) {
                        combined.append('\n');
                    }
                    combined.append(part);
                }
            }
            if (!combined.isEmpty()) {
                return tryParseXml(combined.toString());
            }
        }
        return null;
    }

    private static String stripXmlDeclaration(String xml) {
        return XML_DECLARATION.matcher(xml).replaceFirst("");
    }

    static Document tryParseXml(String xml) {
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

    private static Element findDataElement(Document document) {
        Element root = document.getDocumentElement();
        if (root == null) {
            return null;
        }
        Element fallback = null;
        NodeList nodes = document.getElementsByTagNameNS("*", "data");
        for (int index = 0; index < nodes.getLength(); index++) {
            if (!(nodes.item(index) instanceof Element element)) {
                continue;
            }
            Node parent = element.getParentNode();
            String parentLocal = parent instanceof Element parentElement ? tagName(parentElement) : "";
            if ("datasets".equals(parentLocal) || XFA_DATA_NS.equals(element.getNamespaceURI())) {
                return element;
            }
            if (fallback == null) {
                fallback = element;
            }
        }
        if (fallback != null) {
            return fallback;
        }
        NodeList plainNodes = document.getElementsByTagName("data");
        for (int index = 0; index < plainNodes.getLength(); index++) {
            if (plainNodes.item(index) instanceof Element element) {
                return element;
            }
        }
        return null;
    }

    static List<Element> childElements(Element parent) {
        List<Element> children = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element) {
                children.add(element);
            }
        }
        return children;
    }

    static Element firstChild(Element parent, String localName) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && localName.equals(tagName(element))) {
                return element;
            }
        }
        return null;
    }

    private static TemplateExtraction extractTemplateInfo(List<RawPacket> rawPackets, Runnable checkDeadline) {
        RawPacket templatePacket = findPacket(rawPackets, "template");
        RawPacket xdpPacket = findPacket(rawPackets, "xdp:xdp");
        RawPacket target = templatePacket != null ? templatePacket : xdpPacket;
        if (target == null || target.text().isBlank()) {
            return new TemplateExtraction(false, List.of(), false);
        }

        Document templateDom = tryParseXml(target.text());
        boolean directParsed = templateDom != null;
        if (templateDom == null && xdpPacket != null && target != xdpPacket) {
            templateDom = tryParseXml(xdpPacket.text());
        }
        if (templateDom == null) {
            return new TemplateExtraction(false, List.of(), false);
        }

        Element templateRoot = findTemplateElement(templateDom);
        if (templateRoot == null) {
            return new TemplateExtraction(false, List.of(), false);
        }

        List<XfaTemplateField> fields = new ArrayList<>();
        boolean[] truncated = { false };
        collectTemplateChildren(templateRoot, "", "", 1, fields, truncated, checkDeadline);
        return new TemplateExtraction(directParsed, List.copyOf(fields), truncated[0]);
    }

    static Element findTemplateElement(Document document) {
        Element root = document.getDocumentElement();
        if (root == null) {
            return null;
        }
        if ("template".equals(tagName(root))) {
            return root;
        }
        NodeList nodes = document.getElementsByTagNameNS("*", "template");
        for (int i = 0; i < nodes.getLength(); i++) {
            if (nodes.item(i) instanceof Element element) {
                return element;
            }
        }
        NodeList plain = document.getElementsByTagName("template");
        for (int i = 0; i < plain.getLength(); i++) {
            if (plain.item(i) instanceof Element element) {
                return element;
            }
        }
        return null;
    }

    private static void collectTemplateChildren(Element parent, String parentNodePath, String parentSomPath, int depth,
            List<XfaTemplateField> fields, boolean[] truncated, Runnable checkDeadline) {
        if (truncated[0] || depth > MAX_DEPTH) {
            if (depth > MAX_DEPTH) {
                truncated[0] = true;
            }
            return;
        }
        List<Element> children = childElements(parent);
        Map<String, Integer> nameCounts = new HashMap<>();
        for (Element child : children) {
            String tag = tagName(child).toLowerCase(Locale.ROOT);
            if (!TEMPLATE_CONTAINERS.contains(tag)) {
                continue;
            }
            String attrName = child.getAttribute("name").strip();
            if (!attrName.isEmpty() && !attrName.startsWith("#")) {
                nameCounts.merge(attrName, 1, Integer::sum);
            }
        }
        Map<String, Integer> nameSeen = new HashMap<>();

        for (int idx = 0; idx < children.size(); idx++) {
            checkDeadline.run();
            if (fields.size() >= MAX_TEMPLATE_FIELDS) {
                truncated[0] = true;
                return;
            }
            Element child = children.get(idx);
            String rawTag = tagName(child);
            String lowerTag = rawTag.toLowerCase(Locale.ROOT);
            if (!TEMPLATE_CONTAINERS.contains(lowerTag)) {
                continue;
            }
            String nodePath = parentNodePath.isEmpty() ? Integer.toString(idx) : parentNodePath + "/" + idx;
            String attrName = child.getAttribute("name").strip();
            String nextSom = parentSomPath;
            if (!attrName.isEmpty() && !attrName.startsWith("#")) {
                int total = nameCounts.getOrDefault(attrName, 1);
                int occ = nameSeen.merge(attrName, 1, Integer::sum) - 1;
                String seg = total > 1 ? attrName + "[" + occ + "]" : attrName;
                nextSom = parentSomPath.isEmpty() ? seg : parentSomPath + "." + seg;
            }

            if ("field".equals(rawTag) || "exclGroup".equals(rawTag)) {
                fields.add(toTemplateField(child, nodePath, nextSom, attrName, rawTag));
                if ("exclGroup".equals(rawTag)) {
                    continue;
                }
            }

            collectTemplateChildren(child, nodePath, nextSom, depth + 1, fields, truncated, checkDeadline);
            if (truncated[0]) {
                return;
            }
        }
    }

    private static XfaTemplateField toTemplateField(Element element, String nodePath, String somPath, String name,
            String tag) {
        String uiKind;
        if ("exclGroup".equals(tag)) {
            uiKind = "exclGroup";
        } else {
            Element ui = firstChild(element, "ui");
            List<Element> uiChildren = ui == null ? List.of() : childElements(ui);
            uiKind = uiChildren.isEmpty() ? "unknown" : tagName(uiChildren.getFirst());
        }

        String caption = extractCaptionText(element);
        Element bind = firstChild(element, "bind");
        String rawMatch = bind == null ? "" : bind.getAttribute("match").strip();
        String bindMatch = normalizeBindMatch(rawMatch);
        String rawRef = bind == null ? "" : bind.getAttribute("ref").strip();
        String bindRef = rawRef.isEmpty() ? null : rawRef;
        Element picture = bind == null ? null : firstChild(bind, "picture");
        String rawPattern = picture == null ? "" : (picture.getTextContent() == null ? "" : picture.getTextContent().strip());
        String dataPattern = rawPattern.isEmpty() ? null : rawPattern;

        Element valueEl = firstChild(element, "value");
        List<Element> valChildren = valueEl == null ? List.of() : childElements(valueEl);
        Element valChild = valChildren.isEmpty() ? null : valChildren.getFirst();
        String valueType = valChild == null ? null : tagName(valChild);
        boolean editableValue = !NON_EDITABLE_UI.contains(uiKind.toLowerCase(Locale.ROOT))
                && (valueType == null || !NON_EDITABLE_VALUES.contains(valueType.toLowerCase(Locale.ROOT)));
        String defaultValue = null;
        if (editableValue && valChild != null) {
            String text = valChild.getTextContent();
            if (text != null) {
                defaultValue = text.length() <= 2048 ? text : text.substring(0, 2048);
            }
        }

        String presence = element.getAttribute("presence").strip();
        String access = element.getAttribute("access").strip();

        return new XfaTemplateField(
                nodePath,
                somPath,
                name,
                tag,
                uiKind,
                caption,
                bindMatch,
                bindRef,
                dataPattern,
                defaultValue,
                valueType,
                editableValue,
                presence.isEmpty() ? "visible" : presence,
                access.isEmpty() ? "open" : access);
    }

    static String normalizeBindMatch(String raw) {
        if (raw == null || raw.isBlank()) {
            return "once";
        }
        return switch (raw.strip().toLowerCase(Locale.ROOT)) {
            case "dataref" -> "dataRef";
            case "global" -> "global";
            case "none" -> "none";
            default -> "once";
        };
    }

    private static String extractCaptionText(Element element) {
        Element caption = firstChild(element, "caption");
        if (caption == null) {
            return "";
        }
        Element value = firstChild(caption, "value");
        if (value == null) {
            return "";
        }
        Element text = firstChild(value, "text");
        if (text == null) {
            text = firstChild(value, "exData");
        }
        if (text == null) {
            return "";
        }
        String raw = text.getTextContent();
        if (raw == null) {
            return "";
        }
        String compact = raw.replaceAll("\\s+", " ").strip();
        return compact.length() <= 120 ? compact : compact.substring(0, 120);
    }

    private static void collectSiblings(List<Element> elements, String parentPath, int depth,
            List<XfaEntry> entries, boolean[] truncated, Runnable checkDeadline) {
        if (truncated[0] || depth > MAX_DEPTH) {
            if (depth > MAX_DEPTH) {
                truncated[0] = true;
            }
            return;
        }
        Map<String, Integer> counts = new HashMap<>();
        for (Element element : elements) {
            counts.merge(tagName(element), 1, Integer::sum);
        }
        Map<String, Integer> seen = new HashMap<>();
        for (Element element : elements) {
            checkDeadline.run();
            if (entries.size() >= MAX_ENTRIES) {
                truncated[0] = true;
                return;
            }
            String name = tagName(element);
            int total = counts.getOrDefault(name, 1);
            int occurrence = seen.merge(name, 1, Integer::sum) - 1;
            String segment = total > 1 ? name + "[" + occurrence + "]" : name;
            String path = parentPath.isEmpty() ? segment : parentPath + "." + segment;

            List<Element> children = childElements(element);
            if (children.isEmpty()) {
                String value = element.getTextContent();
                entries.add(new XfaEntry(path, name, value == null ? "" : value));
            } else {
                collectSiblings(children, path, depth + 1, entries, truncated, checkDeadline);
                if (truncated[0]) {
                    return;
                }
            }
        }
    }

    static String tagName(Element element) {
        String local = element.getLocalName();
        if (local != null && !local.isEmpty()) {
            return local;
        }
        String raw = element.getNodeName();
        int colon = raw.indexOf(':');
        return colon >= 0 && colon + 1 < raw.length() ? raw.substring(colon + 1) : raw;
    }

    private static String serializeElement(Element source) {
        try {
            Element copy = (Element) source.cloneNode(true);
            stripContainerWhitespace(copy);
            TransformerFactory factory = TransformerFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
            var transformer = factory.newTransformer();
            transformer.setOutputProperty(OutputKeys.INDENT, "yes");
            transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "no");
            transformer.setOutputProperty(OutputKeys.ENCODING, StandardCharsets.UTF_8.name());
            transformer.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "2");
            StringWriter writer = new StringWriter();
            transformer.transform(new DOMSource(copy), new StreamResult(writer));
            return writer.toString().stripTrailing();
        } catch (TransformerException | IllegalArgumentException e) {
            return null;
        }
    }

    private static void stripContainerWhitespace(Element element) {
        List<Element> childElems = childElements(element);
        if (childElems.isEmpty()) {
            return;
        }
        List<Node> toRemove = new ArrayList<>();
        for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child.getNodeType() == Node.TEXT_NODE && child.getNodeValue() != null
                    && child.getNodeValue().isBlank()) {
                toRemove.add(child);
            }
        }
        for (Node node : toRemove) {
            element.removeChild(node);
        }
        for (Element childElem : childElems) {
            stripContainerWhitespace(childElem);
        }
    }

    private static TruncatedText truncateText(String text, int maxChars) {
        if (text == null) {
            return new TruncatedText(null, false);
        }
        if (text.length() <= maxChars) {
            return new TruncatedText(text, false);
        }
        return new TruncatedText(text.substring(0, maxChars), true);
    }

    private record RawPacket(String name, byte[] bytes, String text) {
    }

    private record TruncatedText(String text, boolean truncated) {
    }

    private record TemplateExtraction(boolean editable, List<XfaTemplateField> fields, boolean truncated) {
    }

    public record XfaTemplateField(
            String nodePath,
            String somPath,
            String name,
            String tag,
            String uiKind,
            String caption,
            String bindMatch,
            String bindRef,
            String dataPattern,
            String defaultValue,
            String valueType,
            boolean editableValue,
            String presence,
            String access) {
    }

    public record XfaEntry(String path, String name, String value) {
    }

    public record XfaPacket(String name, int byteLength, String xml, boolean truncated) {
    }

    public record ExtractedXfa(
            boolean present,
            String dataRoot,
            String dataXml,
            boolean dataXmlTruncated,
            List<XfaEntry> entries,
            boolean entriesTruncated,
            List<XfaPacket> packets,
            boolean templateEditable,
            List<XfaTemplateField> templateFields,
            boolean templateFieldsTruncated) {
    }
}
