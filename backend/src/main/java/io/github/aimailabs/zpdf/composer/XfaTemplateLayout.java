package io.github.aimailabs.zpdf.composer;

import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.MAX_CONTROLS;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.clamp;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.cleanLabel;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.firstNonBlank;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.looksLikeDate;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.round1;
import static io.github.aimailabs.zpdf.composer.XfaTemplateXml.MAX_XFA_DEPTH;
import static io.github.aimailabs.zpdf.composer.XfaTemplateXml.childElements;
import static io.github.aimailabs.zpdf.composer.XfaTemplateXml.firstChild;
import static io.github.aimailabs.zpdf.composer.XfaTemplateXml.localName;
import static io.github.aimailabs.zpdf.composer.XfaTemplateXml.parseDimPt;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import io.github.aimailabs.zpdf.composer.PdfComposerModels.ControlKind;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.LabelPosition;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.Option;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParsedControl;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.TextAlign;
import org.w3c.dom.Element;

final class XfaTemplateLayout {
    private final float pageWidth;
    private final float pageHeight;
    private final List<ParsedControl> controls;
    private final Map<String, String> datasetValues;
    private int currentPage = 1;
    private int seq = 0;

    XfaTemplateLayout(float pageWidth, float pageHeight, List<ParsedControl> controls,
            Map<String, String> datasetValues) {
        this.pageWidth = pageWidth;
        this.pageHeight = pageHeight;
        this.controls = controls;
        this.datasetValues = datasetValues;
    }

    float traverseSubform(Element subform, float originX, float originY, float containerW, int depth) {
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
                kind == ControlKind.SIGNATURE ? "签章处" : null,
                null,
                null,
                null,
                null));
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
                null,
                null,
                null,
                null,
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
                    null,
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
                    null,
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

    private static boolean hasAttr(Element el, String attr) {
        String val = el.getAttribute(attr);
        return val != null && !val.isBlank();
    }
}
