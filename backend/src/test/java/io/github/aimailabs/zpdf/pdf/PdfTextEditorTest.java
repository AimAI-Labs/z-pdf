package io.github.aimailabs.zpdf.pdf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.itextpdf.io.font.constants.StandardFonts;
import com.itextpdf.kernel.font.PdfFontFactory;
import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.PdfStream;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.kernel.pdf.canvas.PdfCanvas;
import com.itextpdf.kernel.pdf.xobject.PdfFormXObject;
import com.itextpdf.kernel.pdf.canvas.parser.EventType;
import com.itextpdf.kernel.pdf.canvas.parser.PdfCanvasProcessor;
import com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor;
import com.itextpdf.kernel.pdf.canvas.parser.data.IEventData;
import com.itextpdf.kernel.pdf.canvas.parser.data.TextRenderInfo;
import com.itextpdf.kernel.pdf.canvas.parser.listener.IEventListener;
import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.github.aimailabs.zpdf.error.ApiProblem;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PdfTextEditorTest {

    @TempDir
    Path tempDir;

    private PdfInspection newInspection() {
        var props = new WorkbenchProperties(
                new WorkbenchProperties.Temp(tempDir.toString(), 1024L),
                new WorkbenchProperties.Features(true, true),
                new WorkbenchProperties.Limits(26_214_400L, 150, 2, 4, Duration.ofSeconds(15)));
        return new PdfInspection(props, new SimpleMeterRegistry());
    }

    private Path sample() throws IOException {
        Path path = tempDir.resolve("sample.pdf");
        try (var document = new PdfDocument(new PdfWriter(Files.newOutputStream(path)))) {
            PdfPage page = document.addNewPage();
            var font = PdfFontFactory.createFont(StandardFonts.HELVETICA);
            new PdfCanvas(page)
                    .beginText().setFontAndSize(font, 12).setTextMatrix(1, 0, 0, 1, 72, 720)
                    .showText("Hello World").endText()
                    .beginText().setFontAndSize(font, 12).setTextMatrix(1, 0, 0, 1, 72, 700)
                    .showText("Move Me").endText();
        }
        return path;
    }

    private String textOf(Path path) {
        var inspection = newInspection();
        return inspection.read(path, document ->
                PdfTextExtractor.getTextFromPage(document.getPage(1)));
    }

    @Test
    void replacesHitTextInPlaceAndMovesAnotherBlock() throws IOException {
        Path source = sample();
        var editor = new PdfTextEditor(newInspection(), "");
        Path target = tempDir.resolve("edited.pdf");
        try (var out = Files.newOutputStream(target)) {
            var outcome = editor.apply(source, out, List.of(
                    new PdfTextEditor.Change(0,
                            List.of(new PdfTextEditor.Rect(72, 718, 150, 734)), "Changed", 72, 720, 12f, false),
                    new PdfTextEditor.Change(0,
                            List.of(new PdfTextEditor.Rect(72, 698, 150, 712)), "Move Me", 220, 600, 12f, false)));
            assertThat(outcome.pageCount()).isEqualTo(1);
            assertThat(outcome.erased()).isEqualTo(2);
            assertThat(outcome.covered()).isZero();
        }
        String text = textOf(target);
        assertThat(text).contains("Changed");
        assertThat(text).doesNotContain("Hello World");
        assertThat(text).contains("Move Me");
    }

    @Test
    void removesTextWithoutRedraw() throws IOException {
        Path source = sample();
        var editor = new PdfTextEditor(newInspection(), "");
        Path target = tempDir.resolve("removed.pdf");
        try (var out = Files.newOutputStream(target)) {
            editor.apply(source, out, List.of(new PdfTextEditor.Change(0,
                    List.of(new PdfTextEditor.Rect(72, 698, 150, 712)), null, 0, 0, null, true)));
        }
        String text = textOf(target);
        assertThat(text).doesNotContain("Move Me");
        assertThat(text).contains("Hello World");
    }

    @Test
    void fallsBackToCoveringWhenNoCommandMatches() throws IOException {
        Path source = sample();
        var editor = new PdfTextEditor(newInspection(), "");
        Path target = tempDir.resolve("covered.pdf");
        PdfTextEditor.Outcome outcome;
        try (var out = Files.newOutputStream(target)) {
            outcome = editor.apply(source, out, List.of(new PdfTextEditor.Change(0,
                    List.of(new PdfTextEditor.Rect(300, 300, 400, 320)), "Fresh", 300, 300, 12f, false)));
        }
        assertThat(outcome.covered()).isEqualTo(1);
        assertThat(outcome.coverFallback()).isTrue();
        assertThat(textOf(target)).contains("Fresh").contains("Hello World");
    }

    @Test
    void keepsPageCountAndOtherContentIntact() throws IOException {
        Path source = sample();
        var editor = new PdfTextEditor(newInspection(), "");
        var buffer = new ByteArrayOutputStream();
        var outcome = editor.apply(source, buffer, List.of(new PdfTextEditor.Change(0,
                List.of(new PdfTextEditor.Rect(72, 718, 150, 734)), "X", 72, 720, 12f, false)));
        assertThat(outcome.pageCount()).isEqualTo(1);
        Path target = tempDir.resolve("intact.pdf");
        Files.write(target, buffer.toByteArray());
        assertThat(textOf(target)).contains("X").contains("Move Me");
    }

    @Test
    void fallsBackToAsianFontForCjkWithoutConfiguredFontPath() throws IOException {
        Path source = sample();
        var editor = new PdfTextEditor(newInspection(), "");
        Path target = tempDir.resolve("cjk.pdf");
        try (var out = Files.newOutputStream(target)) {
            var outcome = editor.apply(source, out, List.of(new PdfTextEditor.Change(0,
                    List.of(new PdfTextEditor.Rect(72, 718, 150, 734)), "你好世界", 72, 720, 12f, false)));
            assertThat(outcome.erased()).isEqualTo(1);
            assertThat(outcome.drawn()).isEqualTo(1);
            assertThat(outcome.fontFallback()).isTrue();
        }
        String text = textOf(target);
        assertThat(text).contains("你好世界");
        assertThat(text).doesNotContain("Hello World");
    }

    @Test
    void preservesCsScnColorAndRestoresTextStyleAfterQ() throws IOException {
        Path source = tempDir.resolve("styled.pdf");
        try (var document = new PdfDocument(new PdfWriter(Files.newOutputStream(source)))) {
            PdfPage page = document.addNewPage();
            var f1 = PdfFontFactory.createFont(StandardFonts.HELVETICA);
            var f2 = PdfFontFactory.createFont(StandardFonts.COURIER);
            page.getResources().addFont(document, f1);
            page.getResources().addFont(document, f2);
            String f1Name = page.getResources().getResourceName(f1).getValue();
            String f2Name = page.getResources().getResourceName(f2).getValue();
            String raw = """
                    /%s 14 Tf
                    /DeviceRGB cs
                    0.8 0.2 0.1 scn
                    q
                    /%s 8 Tf
                    0 0 0 scn
                    BT 1 0 0 1 72 740 Tm (Inner) Tj ET
                    Q
                    BT 1 0 0 1 72 700 Tm (Outer) Tj ET
                    """.formatted(f1Name, f2Name);
            page.getPdfObject().put(com.itextpdf.kernel.pdf.PdfName.Contents,
                    new PdfStream(raw.getBytes(StandardCharsets.US_ASCII)));
        }

        var editor = new PdfTextEditor(newInspection(), "");
        Path target = tempDir.resolve("styled-edited.pdf");
        try (var out = Files.newOutputStream(target)) {
            var outcome = editor.apply(source, out, List.of(new PdfTextEditor.Change(0,
                    List.of(new PdfTextEditor.Rect(70, 695, 130, 718)), "Styled", 72, 700, null, false)));
            assertThat(outcome.erased()).isEqualTo(1);
            assertThat(outcome.covered()).isZero();
        }

        record RenderedRun(String text, float[] rgb, float fontSize) {
        }
        List<RenderedRun> renders = new ArrayList<>();
        newInspection().read(target, document -> {
            new PdfCanvasProcessor(new IEventListener() {
                @Override
                public void eventOccurred(IEventData data, EventType type) {
                    if (type == EventType.RENDER_TEXT && data instanceof TextRenderInfo info) {
                        renders.add(new RenderedRun(
                                info.getText(),
                                info.getFillColor().getColorValue(),
                                info.getFontSize()));
                    }
                }

                @Override
                public Set<EventType> getSupportedEvents() {
                    return Set.of(EventType.RENDER_TEXT);
                }
            }).processPageContent(document.getPage(1));
            return null;
        });

        RenderedRun styledRender = renders.stream()
                .filter(info -> info.text().contains("S"))
                .findFirst()
                .orElseThrow();
        float[] rgb = styledRender.rgb();
        assertThat(rgb[0]).isBetween(0.75f, 0.85f);
        assertThat(rgb[1]).isBetween(0.15f, 0.25f);
        assertThat(rgb[2]).isBetween(0.05f, 0.15f);
        assertThat(styledRender.fontSize()).isEqualTo(14f);
    }

    @Test
    void erasesFakeBoldDuplicateDrawsWithoutConflict() throws IOException {
        Path source = tempDir.resolve("fake-bold.pdf");
        try (var document = new PdfDocument(new PdfWriter(Files.newOutputStream(source)))) {
            PdfPage page = document.addNewPage();
            var font = PdfFontFactory.createFont(StandardFonts.HELVETICA);
            new PdfCanvas(page)
                    .beginText().setFontAndSize(font, 12).setTextMatrix(1, 0, 0, 1, 72f, 720f)
                    .showText("BoldTitle").endText()
                    .beginText().setFontAndSize(font, 12).setTextMatrix(1, 0, 0, 1, 72.25f, 720.1f)
                    .showText("BoldTitle").endText();
        }

        var editor = new PdfTextEditor(newInspection(), "");
        Path target = tempDir.resolve("fake-bold-edited.pdf");
        try (var out = Files.newOutputStream(target)) {
            var outcome = editor.apply(source, out, List.of(new PdfTextEditor.Change(0,
                    List.of(new PdfTextEditor.Rect(71, 718, 140, 734)), "NormalTitle", 72, 720, 12f, false,
                    "BoldTitle")));
            assertThat(outcome.erased()).isEqualTo(1);
            assertThat(outcome.covered()).isZero();
        }
        String text = textOf(target);
        assertThat(text).contains("NormalTitle");
        assertThat(text).doesNotContain("BoldTitle");
    }

    @Test
    void reportsEditIndexAndPageIndexOnAmbiguousConflict() throws IOException {
        Path source = sample();
        var editor = new PdfTextEditor(newInspection(), "");
        var problem = catchThrowableOfType(ApiProblem.class, () -> {
            try (var out = new ByteArrayOutputStream()) {
                editor.apply(source, out, List.of(
                        new PdfTextEditor.Change(0,
                                List.of(new PdfTextEditor.Rect(72, 718, 150, 734)), "Ok", 72, 720, 12f, false),
                        new PdfTextEditor.Change(0,
                                List.of(new PdfTextEditor.Rect(72, 698, 90, 712)), "Partial", 72, 700, 12f, false)));
            }
        });
        assertThat(problem).isNotNull();
        assertThat(problem.detail().getProperties())
                .containsEntry("code", "AMBIGUOUS_TEXT_BLOCK")
                .containsEntry("editIndex", 1)
                .containsEntry("pageIndex", 0);
    }

    @Test
    void addsFreeTextWithCustomColorAndSize() throws IOException {
        Path source = sample();
        var editor = new PdfTextEditor(newInspection(), "");
        Path target = tempDir.resolve("added.pdf");
        try (var out = Files.newOutputStream(target)) {
            var outcome = editor.apply(source, out, List.of(new PdfTextEditor.Change(
                    0, List.of(), "新增批注\n第二行", 100f, 500f, 18f, false, null, new float[] { 0.9f, 0.1f, 0.2f },
                    0f)));
            assertThat(outcome.added()).isEqualTo(1);
            assertThat(outcome.erased()).isZero();
            assertThat(outcome.covered()).isZero();
            assertThat(outcome.drawn()).isEqualTo(1);
        }

        record RenderedRun(String text, float[] rgb, float fontSize) {
        }
        List<RenderedRun> renders = new ArrayList<>();
        newInspection().read(target, document -> {
            new PdfCanvasProcessor(new IEventListener() {
                @Override
                public void eventOccurred(IEventData data, EventType type) {
                    if (type == EventType.RENDER_TEXT && data instanceof TextRenderInfo info) {
                        renders.add(new RenderedRun(
                                info.getText(),
                                info.getFillColor().getColorValue(),
                                info.getFontSize()));
                    }
                }

                @Override
                public Set<EventType> getSupportedEvents() {
                    return Set.of(EventType.RENDER_TEXT);
                }
            }).processPageContent(document.getPage(1));
            return null;
        });

        RenderedRun addedRun = renders.stream()
                .filter(info -> info.text().contains("新") || info.text().contains("增"))
                .findFirst()
                .orElseThrow();
        assertThat(addedRun.rgb()[0]).isBetween(0.85f, 0.95f);
        assertThat(addedRun.rgb()[1]).isBetween(0.05f, 0.15f);
        assertThat(addedRun.fontSize()).isEqualTo(18f);
        String text = textOf(target);
        assertThat(text).contains("新增批注").contains("第二行").contains("Hello World");
    }

    @Test
    void erasesAndRedrawsRotatedTextPreservingAngle() throws IOException {
        Path source = tempDir.resolve("rotated.pdf");
        try (var document = new PdfDocument(new PdfWriter(Files.newOutputStream(source)))) {
            PdfPage page = document.addNewPage();
            var font = PdfFontFactory.createFont(StandardFonts.HELVETICA);
            new PdfCanvas(page)
                    .beginText().setFontAndSize(font, 12)
                    .setTextMatrix(0, 1, -1, 0, 200f, 300f)
                    .showText("Vertical").endText();
        }

        var editor = new PdfTextEditor(newInspection(), "");
        Path target = tempDir.resolve("rotated-edited.pdf");
        try (var out = Files.newOutputStream(target)) {
            var outcome = editor.apply(source, out, List.of(new PdfTextEditor.Change(
                    0, List.of(new PdfTextEditor.Rect(188f, 298f, 204f, 350f)), "Rotated90", 200f, 300f, 12f,
                    false, "Vertical")));
            assertThat(outcome.erased()).isEqualTo(1);
            assertThat(outcome.covered()).isZero();
        }

        List<Float> angles = new ArrayList<>();
        newInspection().read(target, document -> {
            new PdfCanvasProcessor(new IEventListener() {
                @Override
                public void eventOccurred(IEventData data, EventType type) {
                    if (type == EventType.RENDER_TEXT && data instanceof TextRenderInfo info) {
                        var m = info.getTextMatrix();
                        double angle = Math.toDegrees(Math.atan2(m.get(1), m.get(0)));
                        angles.add((float) angle);
                    }
                }

                @Override
                public Set<EventType> getSupportedEvents() {
                    return Set.of(EventType.RENDER_TEXT);
                }
            }).processPageContent(document.getPage(1));
            return null;
        });

        assertThat(textOf(target)).contains("Rotated90").doesNotContain("Vertical");
        assertThat(angles).isNotEmpty();
        assertThat(angles.getFirst()).isBetween(89f, 91f);
    }

    @Test
    void erasesTextAfterInlineImageWithoutFallingBackToCover() throws IOException {
        Path source = tempDir.resolve("inline-image.pdf");
        try (var document = new PdfDocument(new PdfWriter(Files.newOutputStream(source)))) {
            PdfPage page = document.addNewPage();
            var font = PdfFontFactory.createFont(StandardFonts.HELVETICA);
            page.getResources().addFont(document, font);
            String fontName = page.getResources().getResourceName(font).getValue();
            String raw = """
                    q
                    BI /W 1 /H 1 /CS /G /BPC 8 ID \u0000 EI
                    Q
                    BT /%s 12 Tf 1 0 0 1 72 720 Tm (AfterBI) Tj ET
                    """.formatted(fontName);
            page.getPdfObject().put(com.itextpdf.kernel.pdf.PdfName.Contents,
                    new PdfStream(raw.getBytes(StandardCharsets.ISO_8859_1)));
        }

        var editor = new PdfTextEditor(newInspection(), "");
        Path target = tempDir.resolve("inline-image-edited.pdf");
        try (var out = Files.newOutputStream(target)) {
            var outcome = editor.apply(source, out, List.of(new PdfTextEditor.Change(
                    0, List.of(new PdfTextEditor.Rect(71, 717, 130, 734)), "ReplacedBI", 72, 720, 12f, false,
                    "AfterBI")));
            assertThat(outcome.erased()).isEqualTo(1);
            assertThat(outcome.covered()).isZero();
        }
        assertThat(textOf(target)).contains("ReplacedBI").doesNotContain("AfterBI");
    }

    @Test
    void erasesInsideSingleUseFormXObjectAndKeepsSharedPagesIntact() throws IOException {
        Path source = tempDir.resolve("shared-form.pdf");
        try (var document = new PdfDocument(new PdfWriter(Files.newOutputStream(source)))) {
            var font = PdfFontFactory.createFont(StandardFonts.HELVETICA);
            var form = new PdfFormXObject(new Rectangle(0, 0, 300, 100));
            new PdfCanvas(form, document)
                    .beginText().setFontAndSize(font, 12).setTextMatrix(1, 0, 0, 1, 20, 40)
                    .showText("SharedHeader").endText();

            PdfPage p1 = document.addNewPage();
            new PdfCanvas(p1).addXObjectAt(form, 50, 650);

            PdfPage p2 = document.addNewPage();
            new PdfCanvas(p2).addXObjectAt(form, 50, 650);
        }

        var editor = new PdfTextEditor(newInspection(), "");
        Path target = tempDir.resolve("shared-form-edited.pdf");
        try (var out = Files.newOutputStream(target)) {
            var outcome = editor.apply(source, out, List.of(new PdfTextEditor.Change(
                    0, List.of(new PdfTextEditor.Rect(69, 687, 160, 704)), "Page1Only", 70, 690, 12f, false,
                    "SharedHeader")));
            assertThat(outcome.erased()).isEqualTo(1);
            assertThat(outcome.covered()).isZero();
        }

        newInspection().read(target, document -> {
            assertThat(PdfTextExtractor.getTextFromPage(document.getPage(1)))
                    .contains("Page1Only").doesNotContain("SharedHeader");
            assertThat(PdfTextExtractor.getTextFromPage(document.getPage(2)))
                    .contains("SharedHeader").doesNotContain("Page1Only");
            return null;
        });
    }

    @Test
    void fallsBackToCoverWhenSameFormXObjectDrawnTwiceOnSamePage() throws IOException {
        Path source = tempDir.resolve("twice-form.pdf");
        try (var document = new PdfDocument(new PdfWriter(Files.newOutputStream(source)))) {
            var font = PdfFontFactory.createFont(StandardFonts.HELVETICA);
            var form = new PdfFormXObject(new Rectangle(0, 0, 200, 50));
            new PdfCanvas(form, document)
                    .beginText().setFontAndSize(font, 12).setTextMatrix(1, 0, 0, 1, 10, 20)
                    .showText("StampItem").endText();

            PdfPage page = document.addNewPage();
            new PdfCanvas(page)
                    .addXObjectAt(form, 50, 700)
                    .addXObjectAt(form, 50, 600);
        }

        var editor = new PdfTextEditor(newInspection(), "");
        Path target = tempDir.resolve("twice-form-edited.pdf");
        try (var out = Files.newOutputStream(target)) {
            var outcome = editor.apply(source, out, List.of(new PdfTextEditor.Change(
                    0, List.of(new PdfTextEditor.Rect(59, 717, 140, 734)), "UpperChanged", 60, 720, 12f, false,
                    "StampItem")));
            assertThat(outcome.erased()).isZero();
            assertThat(outcome.covered()).isEqualTo(1);
            assertThat(outcome.coverFallback()).isTrue();
        }
        String text = textOf(target);
        assertThat(text).contains("UpperChanged").contains("StampItem");
    }
}
