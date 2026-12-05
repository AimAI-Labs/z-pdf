package io.github.aimailabs.zpdf.pdf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import javax.xml.XMLConstants;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfObject;
import com.itextpdf.kernel.pdf.PdfStream;
import com.itextpdf.kernel.pdf.PdfString;
import io.github.aimailabs.zpdf.error.ApiProblem;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

/**
 * 无状态 XFA 模板字段绑定编辑与写回器：安全修改 /AcroForm/XFA 中 template 分包的字段名、数据绑定与默认值。
 */
@Component
public class PdfXfaTemplateEditor {
    private static final int MAX_CHANGES = 500;
    private static final int MAX_NAME_LENGTH = 256;
    private static final int MAX_REF_LENGTH = 1024;
    private static final int MAX_PATTERN_LENGTH = 256;
    private static final int MAX_VALUE_LENGTH = 4096;
    private static final int MAX_DEPTH = 64;
    private static final Pattern NODE_PATH_PATTERN = Pattern.compile("^\\d+(/\\d+)*$");
    private static final Set<String> ALLOWED_BIND_MATCHES = Set.of("once", "dataRef", "global", "none");
    private static final Set<String> NON_EDITABLE_VALUES = Set.of("exdata", "image", "arc", "line", "rectangle");

    private final PdfInspection inspection;
    private final PdfXfaExtractor xfaExtractor;

    public PdfXfaTemplateEditor(PdfInspection inspection, PdfXfaExtractor xfaExtractor) {
        this.inspection = inspection;
        this.xfaExtractor = xfaExtractor;
    }

    public void apply(Path input, OutputStream output, List<BindingChange> changes) throws IOException {
        validateChanges(changes);
        inspection.edit(input, output, document -> applyToDocument(document, changes));
    }

    public void confirm(Path output, List<BindingChange> changes) {
        var extracted = xfaExtractor.extract(output);
        if (!extracted.present() || extracted.templateFields().isEmpty()) {
            throw new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "SAVED_VALUE_MISMATCH",
                    "The saved PDF does not contain readable XFA template fields.");
        }
        Map<String, PdfXfaExtractor.XfaTemplateField> byPath = new HashMap<>();
        for (var field : extracted.templateFields()) {
            byPath.put(field.nodePath(), field);
        }
        for (BindingChange change : changes) {
            var saved = byPath.get(change.nodePath());
            if (saved == null) {
                throw new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "SAVED_VALUE_MISMATCH",
                        "A modified XFA template field could not be verified after saving.");
            }
            if (!change.bindMatch().equals(saved.bindMatch())) {
                throw new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "SAVED_VALUE_MISMATCH",
                        "XFA bind match did not persist as expected.");
            }
            if ("dataRef".equals(change.bindMatch())) {
                String expectedRef = change.bindRef().strip();
                if (!expectedRef.equals(saved.bindRef())) {
                    throw new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "SAVED_VALUE_MISMATCH",
                            "XFA bind ref did not persist as expected.");
                }
            }
            if (change.name() != null && !change.name().equals(saved.name())) {
                throw new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "SAVED_VALUE_MISMATCH",
                        "XFA field name did not persist as expected.");
            }
        }
    }

    private static void validateChanges(List<BindingChange> changes) {
        if (changes == null || changes.isEmpty() || changes.size() > MAX_CHANGES) {
            throw ApiProblem.badRequest("Provide between 1 and 500 XFA binding changes.");
        }
        Set<String> seenPaths = new HashSet<>();
        for (BindingChange change : changes) {
            if (change == null || change.nodePath() == null || !NODE_PATH_PATTERN.matcher(change.nodePath()).matches()) {
                throw invalidBinding("Invalid template node path.");
            }
            if (change.nodePath().split("/").length > MAX_DEPTH || !seenPaths.add(change.nodePath())) {
                throw invalidBinding("Duplicate or overly deep template node path.");
            }
            if (change.bindMatch() == null || !ALLOWED_BIND_MATCHES.contains(change.bindMatch())) {
                throw invalidBinding("Unsupported XFA bind match mode.");
            }
            if ("dataRef".equals(change.bindMatch())) {
                String ref = change.bindRef() == null ? "" : change.bindRef().strip();
                if (ref.isEmpty() || ref.length() > MAX_REF_LENGTH || hasControlChars(ref, false)) {
                    throw invalidBinding("Binding ref is required and must be valid when match is dataRef.");
                }
            }
            if (change.name() != null) {
                String name = change.name();
                if (name.length() > MAX_NAME_LENGTH || hasControlChars(name, false)) {
                    throw invalidBinding("XFA field name exceeds length or contains control characters.");
                }
                if (!name.isEmpty() && (name.indexOf('.') >= 0 || name.indexOf('[') >= 0
                        || name.indexOf(']') >= 0 || name.codePoints().anyMatch(Character::isWhitespace))) {
                    throw invalidBinding("XFA field name must not contain dots, brackets, or whitespace.");
                }
            }
            if (change.dataPattern() != null) {
                if (change.dataPattern().length() > MAX_PATTERN_LENGTH || hasControlChars(change.dataPattern(), false)) {
                    throw invalidBinding("XFA data pattern is invalid.");
                }
            }
            if (Boolean.TRUE.equals(change.updateDefaultValue()) && change.defaultValue() != null) {
                String value = normalizeLineEndings(change.defaultValue());
                if (value.length() > MAX_VALUE_LENGTH || hasControlChars(value, true)) {
                    throw invalidBinding("XFA default value is too long or contains invalid control characters.");
                }
            }
        }
    }

    private static boolean hasControlChars(String text, boolean allowNewline) {
        return text.codePoints().anyMatch(cp -> Character.isISOControl(cp) && !(allowNewline && cp == '\n'));
    }

    private static String normalizeLineEndings(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static void applyToDocument(PdfDocument document, List<BindingChange> changes) {
        var catalog = document.getCatalog().getPdfObject();
        var form = catalog.getAsDictionary(PdfName.AcroForm);
        PdfObject xfa = form == null ? null : form.get(PdfName.XFA);
        PdfStream targetStream = findTemplateStream(xfa);
        if (targetStream == null) {
            throw templateUnavailable();
        }

        byte[] rawBytes = targetStream.getBytes(true);
        if (rawBytes == null || rawBytes.length == 0) {
            throw templateUnavailable();
        }
        String rawXml = PdfXfaExtractor.decodeXml(rawBytes);
        boolean hadXmlDeclaration = rawXml.stripLeading().startsWith("<?xml");

        Document dom = PdfXfaExtractor.tryParseXml(rawXml);
        if (dom == null) {
            throw templateUnavailable();
        }
        Element templateRoot = PdfXfaExtractor.findTemplateElement(dom);
        if (templateRoot == null) {
            throw templateUnavailable();
        }

        for (BindingChange change : changes) {
            Element field = resolveNode(templateRoot, change.nodePath());
            String tag = PdfXfaExtractor.tagName(field);
            if (!"field".equals(tag) && !"exclGroup".equals(tag)) {
                throw invalidBinding("Target XFA node is not an editable field.");
            }
            if (change.expectedName() != null) {
                String currentName = field.getAttribute("name").strip();
                if (!change.expectedName().strip().equals(currentName)) {
                    throw invalidBinding("Target XFA field does not match expected name.");
                }
            }

            String ns = field.getNamespaceURI();
            if (change.name() != null) {
                if (change.name().isEmpty()) {
                    field.removeAttribute("name");
                } else {
                    field.setAttribute("name", change.name());
                }
            }

            applyBind(dom, field, ns, change);
            if (Boolean.TRUE.equals(change.updateDefaultValue())) {
                applyDefaultValue(dom, field, ns, change.defaultValue());
            }
        }

        byte[] updated = serializeDocument(dom, hadXmlDeclaration);
        targetStream.setData(updated);
        targetStream.setModified();
    }

    private static PdfStream findTemplateStream(PdfObject xfa) {
        if (xfa instanceof PdfStream stream) {
            return stream;
        }
        if (xfa instanceof PdfArray array) {
            for (int i = 0; i + 1 < array.size(); i += 2) {
                PdfString name = array.getAsString(i);
                if (name != null && "template".equalsIgnoreCase(name.toUnicodeString().strip())) {
                    return array.getAsStream(i + 1);
                }
            }
        }
        return null;
    }

    private static Element resolveNode(Element templateRoot, String nodePath) {
        String[] parts = nodePath.split("/");
        Element current = templateRoot;
        for (String part : parts) {
            int index = Integer.parseInt(part);
            List<Element> children = PdfXfaExtractor.childElements(current);
            if (index < 0 || index >= children.size()) {
                throw invalidBinding("Template node path does not exist in this PDF.");
            }
            current = children.get(index);
        }
        return current;
    }

    private static void applyBind(Document dom, Element field, String ns, BindingChange change) {
        Element bind = PdfXfaExtractor.firstChild(field, "bind");
        if (bind == null) {
            bind = createElement(dom, ns, "bind");
            Element valueEl = PdfXfaExtractor.firstChild(field, "value");
            if (valueEl != null) {
                field.insertBefore(bind, valueEl);
            } else {
                field.appendChild(bind);
            }
        }

        bind.setAttribute("match", change.bindMatch());
        if ("dataRef".equals(change.bindMatch())) {
            bind.setAttribute("ref", change.bindRef().strip());
        } else {
            bind.removeAttribute("ref");
        }

        Element picture = PdfXfaExtractor.firstChild(bind, "picture");
        if ("none".equals(change.bindMatch()) || (change.dataPattern() != null && change.dataPattern().isBlank())) {
            if (picture != null) {
                bind.removeChild(picture);
            }
        } else if (change.dataPattern() != null) {
            if (picture == null) {
                picture = createElement(dom, ns, "picture");
                bind.appendChild(picture);
            }
            picture.setTextContent(change.dataPattern().strip());
        }
    }

    private static void applyDefaultValue(Document dom, Element field, String ns, String rawDefaultValue) {
        String normalized = rawDefaultValue == null ? "" : normalizeLineEndings(rawDefaultValue);
        Element valueEl = PdfXfaExtractor.firstChild(field, "value");
        if (valueEl == null) {
            if (normalized.isEmpty()) {
                return;
            }
            valueEl = createElement(dom, ns, "value");
            Element typed = createElement(dom, ns, inferValueTag(field));
            typed.setTextContent(normalized);
            valueEl.appendChild(typed);
            field.appendChild(valueEl);
            return;
        }

        List<Element> children = PdfXfaExtractor.childElements(valueEl);
        if (children.isEmpty()) {
            if (!normalized.isEmpty()) {
                Element typed = createElement(dom, ns, inferValueTag(field));
                typed.setTextContent(normalized);
                valueEl.appendChild(typed);
            }
            return;
        }
        Element valChild = children.getFirst();
        if (NON_EDITABLE_VALUES.contains(PdfXfaExtractor.tagName(valChild).toLowerCase(Locale.ROOT))) {
            throw invalidBinding("Default value type cannot be edited for this field.");
        }
        valChild.setTextContent(normalized);
    }

    private static String inferValueTag(Element field) {
        Element ui = PdfXfaExtractor.firstChild(field, "ui");
        List<Element> uiChildren = ui == null ? List.of() : PdfXfaExtractor.childElements(ui);
        if (uiChildren.isEmpty()) {
            return "text";
        }
        return switch (PdfXfaExtractor.tagName(uiChildren.getFirst()).toLowerCase(Locale.ROOT)) {
            case "numericedit" -> "decimal";
            case "datetimeedit" -> "date";
            default -> "text";
        };
    }

    private static Element createElement(Document dom, String ns, String tag) {
        return (ns != null && !ns.isEmpty()) ? dom.createElementNS(ns, tag) : dom.createElement(tag);
    }

    private static byte[] serializeDocument(Document dom, boolean includeXmlDeclaration) {
        try {
            TransformerFactory factory = TransformerFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
            var transformer = factory.newTransformer();
            transformer.setOutputProperty(OutputKeys.INDENT, "no");
            transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, includeXmlDeclaration ? "no" : "yes");
            transformer.setOutputProperty(OutputKeys.ENCODING, StandardCharsets.UTF_8.name());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            transformer.transform(new DOMSource(dom), new StreamResult(out));
            return out.toByteArray();
        } catch (TransformerException | IllegalArgumentException e) {
            throw new ApiProblem(HttpStatus.INTERNAL_SERVER_ERROR, "XFA_TEMPLATE_SERIALIZE_FAILED",
                    "Failed to serialize updated XFA template.");
        }
    }

    private static ApiProblem templateUnavailable() {
        return new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "XFA_TEMPLATE_UNAVAILABLE",
                "This PDF does not contain an editable XFA template.");
    }

    private static ApiProblem invalidBinding(String message) {
        return new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_XFA_BINDING", message);
    }

    public record BindingChange(
            String nodePath,
            String expectedName,
            String name,
            String bindMatch,
            String bindRef,
            String dataPattern,
            Boolean updateDefaultValue,
            String defaultValue) {
    }
}
