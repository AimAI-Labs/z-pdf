package io.github.aimailabs.zpdf.pdf;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import com.itextpdf.io.font.constants.StandardFonts;
import com.itextpdf.kernel.font.PdfFontFactory;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.kernel.pdf.canvas.PdfCanvas;
import com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor;
import io.github.aimailabs.zpdf.config.WorkbenchProperties;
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
}
