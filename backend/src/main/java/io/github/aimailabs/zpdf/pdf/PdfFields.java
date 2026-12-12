package io.github.aimailabs.zpdf.pdf;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.itextpdf.forms.PdfAcroForm;
import com.itextpdf.forms.fields.PdfChoiceFormField;
import com.itextpdf.forms.fields.PdfFormField;
import com.itextpdf.forms.fields.PdfTextFormField;
import com.itextpdf.io.font.PdfEncodings;
import com.itextpdf.io.font.constants.StandardFonts;
import com.itextpdf.kernel.font.PdfFont;
import com.itextpdf.kernel.font.PdfFontFactory;
import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfStream;
import com.itextpdf.kernel.pdf.PdfString;
import com.itextpdf.kernel.pdf.annot.PdfWidgetAnnotation;
import io.github.aimailabs.zpdf.error.ApiProblem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
public class PdfFields {
    private static final Logger log = LoggerFactory.getLogger(PdfFields.class);
    private static final int MAX_TEXT = 4096;
    private static final int MAX_NAME = 512;
    private static final int MAX_OPTIONS = 200;
    private static final int MAX_CHANGES = 100;
    private static final int MAX_RESPONSE_CHARACTERS = 1_000_000;
    private final PdfInspection inspection;
    private final String fontPath;

    public PdfFields(PdfInspection inspection, @Value("${APP_PDF_FONT_PATH:${app.pdf.font-path:}}") String fontPath) {
        this.inspection = inspection;
        this.fontPath = fontPath;
    }

    public List<Field> read(Path input, boolean editable) {
        return inspection.read(input, document -> read(document, editable));
    }

    public List<Field> read(PdfDocument document, boolean editable) {
        return describe(document, editable).values().stream().map(Binding::field).toList();
    }

    public Map<String, Object> save(Path input, OutputStream output, List<Change> changes) throws IOException {
        if (changes == null || changes.isEmpty() || changes.size() > MAX_CHANGES) {
            throw ApiProblem.badRequest("Provide between 1 and 100 field changes.");
        }
        var names = new HashSet<String>();
        for (Change change : changes) {
            if (change == null || change.fullName() == null || change.fullName().isEmpty()
                    || change.fullName().length() > MAX_NAME || !names.add(change.fullName())) {
                throw ApiProblem.badRequest("Field changes must have distinct, valid field names.");
            }
        }
        log.debug("pdf_fields action=EDIT step=VALIDATED changes={}", changes.size());

        var expected = new LinkedHashMap<String, Object>();
        inspection.edit(input, output, document -> {
            var bindings = describe(document, true);
            var edits = new ArrayList<Runnable>(changes.size());
            PdfFont font = null;
            for (Change change : changes) {
                Binding binding = bindings.get(change.fullName());
                String name = change.fullName();
                if (binding == null || binding.field().readOnly()) {
                    throw fieldError(name, "UNKNOWN_OR_READ_ONLY_FIELD");
                }
                JsonNode value = change.value();
                if (value == null || value.isNull()) {
                    throw fieldError(name, "VALUE_REQUIRED");
                }
                switch (binding.field().kind()) {
                    case CHECKBOX -> {
                        if (!value.isBoolean()) {
                            throw fieldError(name, "EXPECTED_BOOLEAN");
                        }
                        boolean enabled = value.asBoolean();
                        expected.put(name, enabled);
                        edits.add(() -> writeButtons(binding, enabled ? binding.buttons().getFirst().on() : PdfName.OFF));
                    }
                    case RADIO -> {
                        Option option = select(binding.field(), value);
                        PdfName state = binding.buttons().stream().filter(button -> button.export().equals(option.value()))
                                .findFirst().orElseThrow().on();
                        expected.put(name, option.value());
                        edits.add(() -> writeButtons(binding, state));
                    }
                    case TEXT -> {
                        if (!value.isString()) {
                            throw fieldError(name, "EXPECTED_TEXT");
                        }
                        String text = value.asString().replace("\r\n", "\n").replace('\r', '\n');
                        if (text.codePointCount(0, text.length()) > binding.field().maxLength()
                                || (binding.field().required() && text.isEmpty())
                                || text.codePoints().anyMatch(point -> Character.isISOControl(point)
                                        && !(point == '\n' && binding.field().multiline()))) {
                            throw fieldError(name, "INVALID_TEXT");
                        }
                        if (font == null) {
                            font = font();
                        }
                        checkGlyphs(font, text, name);
                        PdfFont selectedFont = font;
                        expected.put(name, text);
                        edits.add(() -> binding.pdfField().setValue(text, selectedFont, binding.pdfField().getFontSize()));
                    }
                    case SELECT -> {
                        Option option = select(binding.field(), value);
                        if (font == null) {
                            font = font();
                        }
                        checkGlyphs(font, option.label(), name);
                        var choice = (PdfChoiceFormField) binding.pdfField();
                        PdfFont selectedFont = font;
                        expected.put(name, option.value());
                        edits.add(() -> {
                            choice.setFont(selectedFont);
                            choice.setListSelected(new int[] { binding.field().options().indexOf(option) });
                        });
                    }
                    default -> throw fieldError(name, "UNKNOWN_OR_READ_ONLY_FIELD");
                }
            }
            edits.forEach(Runnable::run);
        });
        return expected;
    }

    public void confirm(Path output, Map<String, Object> expected) {
        inspection.read(output, document -> {
            var result = describe(document, false);
            for (var entry : expected.entrySet()) {
                var saved = result.get(entry.getKey());
                if (saved == null || !entry.getValue().equals(saved.field().value())) {
                    throw fieldError(entry.getKey(), "SAVED_VALUE_MISMATCH");
                }
                if (!saved.buttons().isEmpty() && saved.pdfField().getValue() instanceof PdfName state
                        && saved.buttons().stream().anyMatch(button -> {
                            var actual = button.annotation().getPdfObject().getAsName(PdfName.AS);
                            return !(button.on().equals(state) ? state : PdfName.OFF).equals(actual);
                        })) {
                    throw fieldError(entry.getKey(), "APPEARANCE_UNAVAILABLE");
                }
                if ((saved.field().kind() == Kind.TEXT || saved.field().kind() == Kind.SELECT)
                        && saved.pdfField().getWidgets().stream().anyMatch(widget -> {
                            var appearances = widget.getPdfObject().getAsDictionary(PdfName.AP);
                            return appearances == null || !(appearances.get(PdfName.N) instanceof PdfStream);
                        })) {
                    throw fieldError(entry.getKey(), "APPEARANCE_UNAVAILABLE");
                }
            }
            return null;
        });
    }

    private PdfFont font() {
        try {
            if (fontPath.isBlank()) {
                return PdfFontFactory.createFont(StandardFonts.HELVETICA);
            }
            return PdfFontFactory.createFont(fontPath, PdfEncodings.IDENTITY_H, PdfFontFactory.EmbeddingStrategy.FORCE_EMBEDDED);
        } catch (IOException | RuntimeException e) {
            log.error("pdf_font result=FAILED reason=UNAVAILABLE type={}", e.getClass().getSimpleName(), e);
            throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "PDF_FONT_UNAVAILABLE",
                    "The configured PDF appearance font is unavailable.");
        }
    }

    private static void checkGlyphs(PdfFont font, String value, String name) {
        if (value.codePoints().anyMatch(point -> point != '\n' && !font.containsGlyph(point))) {
            throw fieldError(name, "FONT_MISSING_GLYPH");
        }
    }

    private static Option select(Field field, JsonNode value) {
        if (!value.isString()) {
            throw fieldError(field.fullName(), "EXPECTED_OPTION");
        }
        return field.options().stream().filter(option -> option.value().equals(value.asString())).findFirst()
                .orElseThrow(() -> fieldError(field.fullName(), "UNKNOWN_OPTION"));
    }

    private static void writeButtons(Binding binding, PdfName state) {
        binding.pdfField().put(PdfName.V, state);
        for (Button button : binding.buttons()) {
            var widget = button.annotation();
            widget.getPdfObject().put(PdfName.AS, button.on().equals(state) ? state : PdfName.OFF);
            widget.setModified();
        }
    }

    private static ApiProblem fieldError(String name, String code) {
        log.warn("pdf_field result=REJECTED code={}", code);
        return new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "FIELD_VALIDATION_FAILED",
                "A field could not be saved.").with("errors", List.of(Map.of("fullName", name, "code", code)));
    }

    private static Map<String, Binding> describe(PdfDocument document, boolean editable) {
        var form = PdfAcroForm.getAcroForm(document, false);
        var result = new LinkedHashMap<String, Binding>();
        if (form == null || form.getPdfObject().containsKey(PdfName.XFA)) {
            return result;
        }
        var pages = indexWidgets(document);
        int characters = 0;
        for (var entry : form.getAllFormFields().entrySet()) {
            String name = entry.getKey();
            PdfFormField field = entry.getValue();
            if (!field.getChildFormFields().isEmpty()) {
                continue;
            }
            if (name == null || name.isEmpty() || name.length() > MAX_NAME) {
                throw PdfInspection.invalid();
            }

            var annotations = field.getWidgets();
            var widgets = annotations.stream().map(annotation -> widget(annotation, pages))
                    .filter(java.util.Objects::nonNull).toList();
            boolean unsupported = widgets.isEmpty() || widgets.size() != annotations.size();
            boolean multiline = false;
            Integer maxLength = null;
            Object value = null;
            List<Option> options = List.of();
            List<Button> buttons = List.of();
            Kind kind = Kind.UNSUPPORTED;

            if (field instanceof PdfTextFormField text && !text.isPassword() && !text.isFileSelect()
                    && !text.isRichText() && !text.isComb()) {
                kind = Kind.TEXT;
                multiline = text.isMultiline();
                int limit = text.getMaxLen();
                maxLength = limit > 0 ? Math.min(limit, MAX_TEXT) : MAX_TEXT;
                var raw = field.getValue();
                unsupported |= raw != null && !(raw instanceof PdfString);
                value = raw instanceof PdfString string ? string.toUnicodeString() : "";
            } else if (PdfName.Sig.equals(field.getFormType())) {
                kind = Kind.SIGNATURE;
            } else if (field instanceof PdfChoiceFormField choice && choice.isCombo() && !choice.isMultiSelect()
                    && !choice.getFieldFlag(1 << 18)) {
                kind = Kind.SELECT;
                options = choiceOptions(field.getPdfObject().getAsArray(PdfName.Opt));
                unsupported |= options.isEmpty();
                var raw = field.getValue();
                unsupported |= raw != null && !(raw instanceof PdfString);
                value = raw instanceof PdfString string ? string.toUnicodeString() : null;
            } else if (PdfName.Btn.equals(field.getFormType()) && !field.getFieldFlag(1 << 16)) {
                boolean radio = field.getFieldFlag(1 << 15);
                kind = radio ? Kind.RADIO : Kind.CHECKBOX;
                buttons = buttonStates(field, annotations, radio);
                unsupported |= buttons.isEmpty();
                var state = field.getValue() instanceof PdfName nameValue ? nameValue : null;
                if (radio) {
                    options = buttons.stream().map(button -> new Option(button.export(), button.export())).distinct().toList();
                    value = buttons.stream().filter(button -> button.on().equals(state)).map(Button::export)
                            .findFirst().orElse(null);
                } else {
                    value = state != null && !PdfName.OFF.equals(state);
                }
            }

            boolean readOnly = !editable || unsupported || kind == Kind.SIGNATURE || kind == Kind.UNSUPPORTED
                    || field.isReadOnly();
            characters += name.length() + (value instanceof String text ? text.length() : 0);
            for (Option option : options) {
                characters += option.value().length() + option.label().length();
            }
            if (characters > MAX_RESPONSE_CHARACTERS) {
                throw PdfInspection.invalid();
            }
            result.put(name, new Binding(field,
                    new Field(name, kind, value, readOnly, field.isRequired(), multiline, maxLength, options, widgets),
                    buttons));
        }
        return result;
    }

    static Map<PdfDictionary, Integer> indexWidgets(PdfDocument document) {
        var pages = new HashMap<PdfDictionary, Integer>();
        int count = 0;
        for (int index = 0; index < document.getNumberOfPages(); index++) {
            var page = document.getPage(index + 1).getPdfObject();
            var entries = page.getAsArray(PdfName.Annots);
            if (entries == null) {
                continue;
            }
            count += entries.size();
            if (count > 10_000) {
                throw PdfInspection.invalid();
            }
            for (int item = 0; item < entries.size(); item++) {
                var annotation = entries.getAsDictionary(item);
                if (annotation != null && PdfName.Widget.equals(annotation.getAsName(PdfName.Subtype))) {
                    if (pages.put(annotation, index) != null) {
                        throw PdfInspection.invalid();
                    }
                }
            }
        }
        return pages;
    }

    private static Widget widget(PdfWidgetAnnotation annotation, Map<PdfDictionary, Integer> pages) {
        Integer page = pages.get(annotation.getPdfObject());
        PdfArray rect = annotation.getRectangle();
        if (page == null || rect == null || rect.size() != 4) {
            return null;
        }
        double[] values = new double[4];
        for (int index = 0; index < values.length; index++) {
            var coordinate = rect.getAsNumber(index);
            if (coordinate == null || !Double.isFinite(coordinate.doubleValue())) {
                return null;
            }
            values[index] = coordinate.doubleValue();
        }
        return new Widget(page, List.of(Math.min(values[0], values[2]), Math.min(values[1], values[3]),
                Math.max(values[0], values[2]), Math.max(values[1], values[3])));
    }

    private static List<Option> choiceOptions(PdfArray raw) {
        if (raw == null || raw.size() > MAX_OPTIONS) {
            return List.of();
        }
        var options = new ArrayList<Option>();
        var seen = new HashSet<String>();
        for (int index = 0; index < raw.size(); index++) {
            var value = raw.getAsString(index);
            var label = value;
            if (value == null) {
                var pair = raw.getAsArray(index);
                if (pair == null || pair.size() != 2) {
                    return List.of();
                }
                value = pair.getAsString(0);
                label = pair.getAsString(1);
            }
            if (value == null || label == null) {
                return List.of();
            }
            String exported = value.toUnicodeString();
            String displayed = label.toUnicodeString();
            if (exported.length() > MAX_TEXT || displayed.length() > MAX_TEXT || !seen.add(exported)) {
                return List.of();
            }
            options.add(new Option(exported, displayed));
        }
        return options;
    }

    private static List<Button> buttonStates(PdfFormField field, List<PdfWidgetAnnotation> widgets, boolean radio) {
        PdfArray exports = field.getPdfObject().getAsArray(PdfName.Opt);
        if (exports != null && exports.size() != widgets.size()) {
            return List.of();
        }
        if (widgets.size() > MAX_OPTIONS) {
            return List.of();
        }
        var buttons = new ArrayList<Button>();
        var onToExport = new HashMap<PdfName, String>();
        var exportToOn = new HashMap<String, PdfName>();
        for (int index = 0; index < widgets.size(); index++) {
            var widget = widgets.get(index);
            var dictionary = widget.getPdfObject().getAsDictionary(PdfName.AP);
            var normal = dictionary == null ? null : dictionary.getAsDictionary(PdfName.N);
            if (normal == null || normal.size() != 2 || !(normal.get(PdfName.OFF) instanceof PdfStream)) {
                return List.of();
            }
            PdfName on = normal.keySet().stream().filter(key -> !key.equals(PdfName.OFF)).findFirst().orElseThrow();
            if (!(normal.get(on) instanceof PdfStream)) {
                return List.of();
            }

            var explicit = exports == null ? null : exports.getAsString(index);
            if (exports != null && explicit == null) {
                return List.of();
            }
            String export = explicit == null ? on.getValue() : explicit.toUnicodeString();
            if (export.length() > MAX_TEXT || (!radio && !buttons.isEmpty() && !on.equals(buttons.getFirst().on()))) {
                return List.of();
            }
            String knownExport = onToExport.putIfAbsent(on, export);
            PdfName knownOn = exportToOn.putIfAbsent(export, on);
            if (radio && ((knownExport != null && (!knownExport.equals(export) || !field.getFieldFlag(1 << 25)))
                    || (knownOn != null && !knownOn.equals(on)))) {
                return List.of();
            }
            buttons.add(new Button(widget, on, export));
        }
        return buttons;
    }

    private record Binding(PdfFormField pdfField, Field field, List<Button> buttons) {
    }

    private record Button(PdfWidgetAnnotation annotation, PdfName on, String export) {
    }

    public enum Kind {
        TEXT, CHECKBOX, RADIO, SELECT, SIGNATURE, UNSUPPORTED
    }

    public record Option(String value, String label) {
    }

    public record Widget(int pageIndex, List<Double> rect) {
    }

    public record Field(String fullName, Kind kind, Object value, boolean readOnly, boolean required,
            boolean multiline, Integer maxLength, List<Option> options, List<Widget> widgets) {
    }

    public record Change(String fullName, JsonNode value) {
    }
}
