package io.github.aimailabs.zpdf.pdf;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.canvas.parser.EventType;
import com.itextpdf.kernel.pdf.canvas.parser.PdfCanvasProcessor;
import com.itextpdf.kernel.pdf.canvas.parser.data.IEventData;
import com.itextpdf.kernel.pdf.canvas.parser.data.TextRenderInfo;
import com.itextpdf.kernel.pdf.canvas.parser.filter.TextRegionEventFilter;
import com.itextpdf.kernel.pdf.canvas.parser.listener.FilteredEventListener;
import com.itextpdf.kernel.pdf.canvas.parser.listener.LocationTextExtractionStrategy;
import io.github.aimailabs.zpdf.api.ApiProblem;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
public class RegisteredTemplates {
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_.-]{1,80}");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final int MAX_REGIONS = 32;
    private static final int MAX_FIELD_LENGTH = 4096;
    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final PdfInspection inspection;
    private final Map<String, TemplateGenerator> generators;

    public RegisteredTemplates(JdbcClient jdbc, ObjectMapper json, PdfInspection inspection,
            List<TemplateGenerator> generators) {
        this.jdbc = jdbc;
        this.json = json;
        this.inspection = inspection;
        this.generators = generators.stream()
                .collect(Collectors.toUnmodifiableMap(TemplateGenerator::key, Function.identity()));
    }

    public Reference match(String key, String revision, Path pdf) {
        if (key == null && revision == null) {
            return null;
        }
        if (key == null || !ID.matcher(key).matches() || (revision != null && !ID.matcher(revision).matches())) {
            throw ApiProblem.badRequest("The candidate template key or revision is invalid.");
        }
        var query = jdbc.sql("""
                SELECT revision, mapping::text FROM template_revision
                WHERE template_key = :key AND status = 'APPROVED'
                """ + (revision == null ? "" : " AND revision = :revision")
                + " ORDER BY revision LIMIT 9")
                .param("key", key);
        if (revision != null) {
            query.param("revision", revision);
        }
        var candidates = query.query((row, index) -> new Candidate(row.getString(1), row.getString(2))).list();
        if (candidates.isEmpty() || candidates.size() > 8) {
            return null;
        }

        return inspection.read(pdf, document -> {
            Reference matched = null;
            for (var candidate : candidates) {
                try {
                    var mapping = parse(candidate.mapping());
                    if (matches(document, mapping) && mapping.fields().stream().allMatch(field -> fits(document, field))) {
                        if (matched != null) {
                            return null;
                        }
                        matched = new Reference(key, candidate.revision(), mapping.generatorKey());
                    }
                } catch (ApiProblem ignored) {
                    // A candidate that cannot be matched does not make an otherwise valid PDF unusable.
                }
            }
            return matched;
        });
    }

    public boolean canGenerate(Reference reference) {
        return reference != null && reference.generatorKey() != null && generators.containsKey(reference.generatorKey());
    }

    public List<PdfFields.Field> fields(Reference reference, Path file, boolean editable) {
        Mapping mapping = mapping(reference);
        var values = inspection.read(file, document -> {
            if (!matches(document, mapping)) {
                throw extractionFailed();
            }
            return extract(document, mapping.fields());
        });
        return mapping.fields().stream().map(field -> new PdfFields.Field(field.name(), PdfFields.Kind.TEXT,
                values.get(field.name()), !editable || !field.editable(), field.required(), false, MAX_FIELD_LENGTH,
                List.of(), List.of(new PdfFields.Widget(field.pageIndex(), field.rect())))).toList();
    }

    public Map<String, String> generate(Reference reference, Path source, OutputStream output, List<PdfFields.Change> changes)
            throws IOException {
        if (!canGenerate(reference)) {
            throw new ApiProblem(HttpStatus.CONFLICT, "DOCUMENT_READ_ONLY", "This template cannot be regenerated.");
        }
        if (changes == null || changes.isEmpty() || changes.size() > MAX_REGIONS) {
            throw ApiProblem.badRequest("Provide a valid set of template field changes.");
        }
        var fields = fields(reference, source, true);
        var index = fields.stream().collect(Collectors.toMap(PdfFields.Field::fullName, Function.identity()));
        var values = new LinkedHashMap<String, String>();
        fields.forEach(field -> values.put(field.fullName(), (String) field.value()));
        var seen = new HashSet<String>();
        for (var change : changes) {
            if (change == null || change.fullName() == null || !seen.add(change.fullName())) {
                throw ApiProblem.badRequest("Template field changes must have distinct names.");
            }
            var field = index.get(change.fullName());
            if (field == null || field.readOnly() || change.value() == null || !change.value().isString()) {
                throw fieldError(change.fullName(), "UNKNOWN_OR_READ_ONLY_FIELD");
            }
            String value = change.value().asString();
            if (value.length() > MAX_FIELD_LENGTH || (field.required() && value.isBlank())
                    || value.codePoints().anyMatch(Character::isISOControl)) {
                throw fieldError(change.fullName(), "INVALID_TEXT");
            }
            values.put(field.fullName(), normalize(value));
        }
        generators.get(reference.generatorKey()).generate(reference.key(), reference.revision(), source, Map.copyOf(values), output);
        return values;
    }

    public void confirm(Reference reference, Path candidate, Map<String, String> expected) {
        for (var field : fields(reference, candidate, false)) {
            if (!Objects.equals(expected.get(field.fullName()), field.value())) {
                throw fieldError(field.fullName(), "SAVED_VALUE_MISMATCH");
            }
        }
    }

    private Mapping mapping(Reference reference) {
        return jdbc.sql("""
                SELECT mapping::text FROM template_revision
                WHERE template_key = ? AND revision = ? AND status IN ('APPROVED', 'RETIRED')
                """)
                .params(reference.key(), reference.revision())
                .query(String.class).optional().map(this::parse).orElseThrow(RegisteredTemplates::extractionFailed);
    }

    private Mapping parse(String value) {
        try {
            var mapping = json.readValue(value, Mapping.class);
            if (mapping == null || mapping.anchors() == null || mapping.anchors().isEmpty() || mapping.anchors().size() > 4
                    || mapping.fields() == null || mapping.fields().isEmpty() || mapping.fields().size() > MAX_REGIONS
                    || (mapping.generatorKey() != null && !ID.matcher(mapping.generatorKey()).matches())) {
                throw extractionFailed();
            }
            var names = new HashSet<String>();
            for (Region field : mapping.fields()) {
                if (!validRegion(field) || field.name() == null || !ID.matcher(field.name()).matches()
                        || !names.add(field.name())) {
                    throw extractionFailed();
                }
            }
            for (Region anchor : mapping.anchors()) {
                if (!validRegion(anchor) || anchor.expected() == null || anchor.expected().isBlank()
                        || anchor.expected().length() > MAX_FIELD_LENGTH) {
                    throw extractionFailed();
                }
            }
            return mapping;
        } catch (RuntimeException e) {
            throw extractionFailed();
        }
    }

    private static boolean validRegion(Region region) {
        if (region == null || region.pageIndex() < 0 || region.rect() == null || region.rect().size() != 4
                || region.rect().stream().anyMatch(value -> value == null || !Double.isFinite(value) || Math.abs(value) > 100_000)) {
            return false;
        }
        var rect = region.rect();
        return rect.get(0) < rect.get(2) && rect.get(1) < rect.get(3);
    }

    private static boolean matches(PdfDocument document, Mapping mapping) {
        if (mapping.anchors().stream().anyMatch(region -> region.pageIndex() >= document.getNumberOfPages())) {
            return false;
        }
        var groups = mapping.anchors().stream().collect(Collectors.groupingBy(Region::pageIndex));
        for (var page : groups.entrySet()) {
            var regions = page.getValue();
            var texts = pageText(document, page.getKey(), regions);
            for (int index = 0; index < regions.size(); index++) {
                if (!texts.get(index).equals(normalize(regions.get(index).expected()))) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Map<String, String> extract(PdfDocument document, List<Region> fields) {
        var values = new LinkedHashMap<String, String>();
        var pages = fields.stream().collect(Collectors.groupingBy(Region::pageIndex));
        for (var group : pages.entrySet()) {
            if (group.getKey() >= document.getNumberOfPages()) {
                throw extractionFailed();
            }
            var regions = group.getValue();
            var texts = pageText(document, group.getKey(), regions);
            for (int index = 0; index < regions.size(); index++) {
                values.put(regions.get(index).name(), texts.get(index));
            }
        }
        return values;
    }

    private static List<String> pageText(PdfDocument document, int pageIndex, List<Region> regions) {
        var listener = new FilteredEventListener();
        var strategies = new ArrayList<LocationTextExtractionStrategy>();
        var page = document.getPage(pageIndex + 1);
        var crop = page.getCropBox();

        for (var region : regions) {
            var rect = region.rect();
            float x = rect.get(0).floatValue();
            float y = rect.get(1).floatValue();
            float right = rect.get(2).floatValue();
            float top = rect.get(3).floatValue();
            if (x < crop.getLeft() || y < crop.getBottom() || right > crop.getRight() || top > crop.getTop()) {
                throw extractionFailed();
            }
            var strategy = new BoundedText();
            listener.attachEventListener(strategy, new TextRegionEventFilter(new Rectangle(x, y, right - x, top - y)));
            strategies.add(strategy);
        }
        new PdfCanvasProcessor(listener).processPageContent(page);
        return strategies.stream().map(strategy -> normalize(strategy.getResultantText())).peek(text -> {
            if (text.length() > MAX_FIELD_LENGTH) {
                throw extractionFailed();
            }
        }).toList();
    }

    private static String normalize(String value) {
        return WHITESPACE.matcher(value).replaceAll(" ").strip();
    }

    private static boolean fits(PdfDocument document, Region region) {
        if (region.pageIndex() >= document.getNumberOfPages()) {
            return false;
        }
        var crop = document.getPage(region.pageIndex() + 1).getCropBox();
        var rect = region.rect();
        return rect.get(0) >= crop.getLeft() && rect.get(1) >= crop.getBottom()
                && rect.get(2) <= crop.getRight() && rect.get(3) <= crop.getTop();
    }

    private static ApiProblem extractionFailed() {
        return new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "TEMPLATE_EXTRACTION_FAILED",
                "The approved template fields could not be read.");
    }

    private static ApiProblem fieldError(String field, String code) {
        return new ApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, "FIELD_VALIDATION_FAILED",
                "A template field could not be saved.").with("errors", List.of(Map.of("fullName", field, "code", code)));
    }

    private static final class BoundedText extends LocationTextExtractionStrategy {
        private int characters;

        @Override
        public void eventOccurred(IEventData data, EventType type) {
            if (data instanceof TextRenderInfo text) {
                characters += Math.max(1, text.getText().length());
                if (characters > MAX_FIELD_LENGTH) {
                    throw extractionFailed();
                }
            }
            super.eventOccurred(data, type);
        }
    }

    public record Reference(String key, String revision, String generatorKey) {
    }

    private record Candidate(String revision, String mapping) {
    }

    private record Mapping(List<Region> anchors, List<Region> fields, String generatorKey) {
    }

    private record Region(String name, int pageIndex, List<Double> rect, String expected, boolean editable, boolean required) {
    }
}
