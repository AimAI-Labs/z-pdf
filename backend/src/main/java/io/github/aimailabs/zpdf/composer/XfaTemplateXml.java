package io.github.aimailabs.zpdf.composer;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

final class XfaTemplateXml {
    static final int MAX_XFA_DEPTH = 64;
    private static final Pattern DIM_PATTERN = Pattern.compile("^\\s*(-?\\d+(?:\\.\\d+)?)\\s*(pt|in|mm|cm)?\\s*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern XML_DECL = Pattern.compile("^\\s*<\\?xml\\b[^>]*\\?>\\s*", Pattern.CASE_INSENSITIVE);

    static String stripDeclaration(String xml) {
        return XML_DECL.matcher(xml).replaceFirst("");
    }

    static Document tryParseSecureXml(String xml) {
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

    static String decodeXml(byte[] bytes) {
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

    static List<Element> childElements(Element parent) {
        List<Element> list = new ArrayList<>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e) {
                list.add(e);
            }
        }
        return list;
    }

    static Element firstChild(Element parent, String local) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && local.equals(localName(e))) {
                return e;
            }
        }
        return null;
    }

    static Element findElementByLocalName(Element root, String target) {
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

    static List<Element> findAllElementsByLocalName(Element root, String target) {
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

    static String localName(Element el) {
        String local = el.getLocalName();
        if (local != null && !local.isEmpty()) {
            return local;
        }
        String raw = el.getNodeName();
        int idx = raw.indexOf(':');
        return idx >= 0 && idx + 1 < raw.length() ? raw.substring(idx + 1) : raw;
    }

    static float parseDimPt(String raw, float fallback) {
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
}
