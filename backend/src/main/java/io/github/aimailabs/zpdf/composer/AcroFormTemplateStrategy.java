package io.github.aimailabs.zpdf.composer;

import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.MAX_CONTROLS;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.cleanLabel;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.firstNonBlank;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.looksLikeDate;
import static io.github.aimailabs.zpdf.composer.TemplateControlSupport.round1;
import static io.github.aimailabs.zpdf.composer.TemplatePageGeometry.findNearbyLabel;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.itextpdf.forms.PdfAcroForm;
import com.itextpdf.forms.fields.PdfChoiceFormField;
import com.itextpdf.forms.fields.PdfFormField;
import com.itextpdf.forms.fields.PdfTextFormField;
import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfObject;
import com.itextpdf.kernel.pdf.PdfString;
import com.itextpdf.kernel.pdf.annot.PdfWidgetAnnotation;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ControlKind;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.LabelPosition;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.Option;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParsedControl;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.ParsedPage;
import io.github.aimailabs.zpdf.composer.PdfComposerModels.TextAlign;
import io.github.aimailabs.zpdf.composer.TemplatePageGeometry.Box;
import io.github.aimailabs.zpdf.composer.TemplatePageGeometry.TextSpan;

final class AcroFormTemplateStrategy implements TemplateParsingStrategy {
    @Override
    public Result parse(PdfDocument document, List<ParsedPage> pages) {
        PdfAcroForm form = PdfAcroForm.getAcroForm(document, false);
        if (form == null) {
            return new Result(pages, List.of());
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
                    p -> TemplatePageGeometry.collect(document.getPage(p)).spans());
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
                PdfObject raw = field.getDefaultValue();
                if (raw instanceof PdfString str) {
                    defaultValue = str.toUnicodeString();
                }
            } else if (PdfName.Sig.equals(field.getFormType())) {
                kind = ControlKind.SIGNATURE;
                placeholder = "签章处";
            } else if (field instanceof PdfChoiceFormField choice) {
                kind = ControlKind.SELECT;
                options = extractChoiceOptions(field.getPdfObject().getAsArray(PdfName.Opt));
                PdfObject raw = field.getDefaultValue();
                if (raw instanceof PdfArray array && array.size() == 1) {
                    raw = array.get(0);
                }
                if (raw instanceof PdfString str) {
                    defaultValue = str.toUnicodeString();
                }
            } else if (PdfName.Btn.equals(field.getFormType()) && !field.getFieldFlag(1 << 16)) {
                kind = ControlKind.CHECKBOX;
                PdfObject raw = field.getDefaultValue();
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
                    placeholder,
                    null,
                    null,
                    null,
                    null));
        }
        return new Result(pages, result);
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
            List<TextSpan> spans = pageTexts.computeIfAbsent(p,
                    idx -> TemplatePageGeometry.collect(document.getPage(idx)).spans());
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
        String defaultVal = field.getDefaultValue() instanceof PdfName name && !PdfName.OFF.equals(name)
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
                null,
                null,
                null,
                null,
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
}
