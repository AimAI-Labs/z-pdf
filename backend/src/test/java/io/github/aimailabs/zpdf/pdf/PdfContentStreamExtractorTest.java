package io.github.aimailabs.zpdf.pdf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;

import com.itextpdf.io.font.constants.StandardFonts;
import com.itextpdf.kernel.font.PdfFont;
import com.itextpdf.kernel.font.PdfFontFactory;
import com.itextpdf.kernel.geom.PageSize;
import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfNumber;
import com.itextpdf.kernel.pdf.PdfStream;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.kernel.pdf.canvas.PdfCanvas;
import com.itextpdf.kernel.pdf.xobject.PdfImageXObject;
import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PdfContentStreamExtractorTest {

    @TempDir
    Path tempDir;

    private PdfInspection newInspection() {
        var props = new WorkbenchProperties(
                new WorkbenchProperties.Temp(tempDir.toString(), 1024L),
                new WorkbenchProperties.Features(false, true),
                new WorkbenchProperties.Limits(26_214_400L, 150, 2, 4, Duration.ofSeconds(15)));
        return new PdfInspection(props, new SimpleMeterRegistry());
    }

    @Test
    void extractsTextAndImageEventsAndRawContentStreamAcrossPages() throws IOException {
        Path pdf = createTwoPageSamplePdf();
        var extractor = new PdfContentStreamExtractor(newInspection());

        var result = extractor.extract(pdf);

        assertThat(result.pageCount()).isEqualTo(2);
        assertThat(result.eventsTruncated()).isFalse();
        assertThat(result.pages()).hasSize(2);

        var page1 = result.pages().getFirst();
        assertThat(page1.pageNumber()).isEqualTo(1);
        assertThat(page1.width()).isCloseTo(PageSize.A4.getWidth(), within(0.5f));
        assertThat(page1.height()).isCloseTo(PageSize.A4.getHeight(), within(0.5f));
        assertThat(page1.contentStreamTruncated()).isFalse();
        assertThat(page1.contentStreamByteLength()).isGreaterThan(0);
        assertThat(page1.contentStream()).contains("BT").contains("ET").contains("Do");

        var textEvents = page1.events().stream()
                .filter(PdfContentStreamExtractor.TextEvent.class::isInstance)
                .map(PdfContentStreamExtractor.TextEvent.class::cast)
                .toList();
        assertThat(textEvents).hasSize(2);
        assertThat(textEvents.get(0).type()).isEqualTo("TEXT");
        assertThat(textEvents.get(0).text()).isEqualTo("  Alpha  ");
        assertThat(textEvents.get(0).baseline().x()).isCloseTo(72f, within(1f));
        assertThat(textEvents.get(0).baseline().y()).isCloseTo(700f, within(1f));
        assertThat(textEvents.get(0).baseline().width()).isGreaterThan(0f);
        assertThat(textEvents.get(0).rect()).hasSize(4);
        assertThat(textEvents.get(0).rect().get(2)).isGreaterThan(textEvents.get(0).rect().get(0));
        assertThat(textEvents.get(0).rect().get(3)).isGreaterThan(textEvents.get(0).rect().get(1));
        assertThat(textEvents.get(0).fontName()).containsIgnoringCase("Helvetica");
        assertThat(textEvents.get(0).fontSize()).isCloseTo(12f, within(0.5f));

        assertThat(textEvents.get(1).text()).isEqualTo("Beta");

        var imageEvents = page1.events().stream()
                .filter(PdfContentStreamExtractor.ImageEvent.class::isInstance)
                .map(PdfContentStreamExtractor.ImageEvent.class::cast)
                .toList();
        assertThat(imageEvents).hasSize(1);
        var image = imageEvents.getFirst();
        assertThat(image.type()).isEqualTo("IMAGE");
        assertThat(image.baseline()).isNull();
        assertThat(image.inline()).isFalse();
        assertThat(image.resourceName()).isNotBlank();
        assertThat(image.pixelWidth()).isEqualTo(2);
        assertThat(image.pixelHeight()).isEqualTo(2);
        assertThat(image.rect().get(0)).isCloseTo(400f, within(1f));
        assertThat(image.rect().get(1)).isCloseTo(100f, within(1f));
        assertThat(image.rect().get(2)).isCloseTo(520f, within(1f));
        assertThat(image.rect().get(3)).isCloseTo(180f, within(1f));

        var page2 = result.pages().get(1);
        assertThat(page2.pageNumber()).isEqualTo(2);
        assertThat(page2.events()).hasSize(1);
        assertThat(page2.events().getFirst()).isInstanceOf(PdfContentStreamExtractor.TextEvent.class);
        assertThat(((PdfContentStreamExtractor.TextEvent) page2.events().getFirst()).text()).isEqualTo("Gamma");
    }

    @Test
    void extractsStrokeAndFilledLineEventsWithPageCoordinates() throws IOException {
        Path pdf = tempDir.resolve("sample-lines.pdf");
        try (var document = new PdfDocument(new PdfWriter(pdf.toFile()))) {
            var page = document.addNewPage(PageSize.A4);
            new PdfCanvas(page)
                    .setLineWidth(0.5f)
                    .moveTo(50f, 700f)
                    .lineTo(250f, 700f)
                    .stroke()
                    .moveTo(50f, 680f)
                    .lineTo(50f, 500f)
                    .lineTo(200f, 500f)
                    .stroke()
                    .rectangle(300f, 400f, 100f, 50f)
                    .stroke();
        }

        var result = new PdfContentStreamExtractor(newInspection()).extract(pdf);

        var lineEvents = result.pages().getFirst().events().stream()
                .filter(PdfContentStreamExtractor.LineEvent.class::isInstance)
                .map(PdfContentStreamExtractor.LineEvent.class::cast)
                .toList();
        assertThat(lineEvents).hasSize(3);

        var horizontal = lineEvents.get(0);
        assertThat(horizontal.type()).isEqualTo("LINE");
        assertThat(horizontal.baseline()).isNull();
        assertThat(horizontal.stroke()).isTrue();
        assertThat(horizontal.fill()).isFalse();
        assertThat(horizontal.lineWidth()).isCloseTo(0.5f, within(0.01f));
        assertThat(horizontal.closed()).isFalse();
        assertThat(horizontal.segments()).hasSize(1);
        assertThat(horizontal.segments().getFirst())
                .containsExactly(50f, 700f, 250f, 700f);
        assertThat(horizontal.rect().get(0)).isCloseTo(50f, within(0.1f));
        assertThat(horizontal.rect().get(1)).isCloseTo(700f, within(0.1f));
        assertThat(horizontal.rect().get(2)).isCloseTo(250f, within(0.1f));
        assertThat(horizontal.rect().get(3)).isCloseTo(700f, within(0.1f));

        var polyline = lineEvents.get(1);
        assertThat(polyline.segments()).hasSize(2);

        var rectangle = lineEvents.get(2);
        assertThat(rectangle.closed()).isTrue();
        assertThat(rectangle.segments()).hasSize(4);
        assertThat(rectangle.rect().get(0)).isCloseTo(300f, within(0.1f));
        assertThat(rectangle.rect().get(1)).isCloseTo(400f, within(0.1f));
        assertThat(rectangle.rect().get(2)).isCloseTo(400f, within(0.1f));
        assertThat(rectangle.rect().get(3)).isCloseTo(450f, within(0.1f));
        assertThat(result.eventsTruncated()).isFalse();
    }

    @Test
    void escapesNonPrintableBinaryBytesInRawContentStream() {
        byte[] raw = new byte[] { 'B', 'T', '\n', '\t', 0x00, 0x1B, (byte) 0xFF, ' ', 'E', 'T' };

        String formatted = PdfStreamCommandFormatter.formatContentBytes(raw, raw.length);

        assertThat(formatted).isEqualTo("BT\n\t\\x00\\x1B\\xFF ET");
    }

    @Test
    void enforcesEventAndRawStreamByteLimitsGracefully() throws IOException {
        Path pdf = createTwoPageSamplePdf();
        var extractor = new PdfContentStreamExtractor(
                newInspection(), 2, 16, 16, PdfContentStreamExtractor.DEFAULT_MAX_TOTAL_SEGMENTS);

        var result = extractor.extract(pdf);

        assertThat(result.eventsTruncated()).isTrue();
        assertThat(result.totalEvents()).isEqualTo(2);
        assertThat(result.pages()).hasSize(2);

        var page1 = result.pages().get(0);
        assertThat(page1.events()).hasSize(2);
        assertThat(page1.contentStreamTruncated()).isTrue();
        assertThat(page1.contentStreamByteLength()).isGreaterThan(16);
        assertThat(page1.contentStream()).isNotEmpty();

        var page2 = result.pages().get(1);
        assertThat(page2.events()).isEmpty();
        assertThat(page2.contentStreamTruncated()).isTrue();
        assertThat(page2.contentStreamByteLength()).isNull();
        assertThat(page2.contentStream()).isEmpty();
    }

    @Test
    void extractsChineseTextWithAsianCMapFont() throws IOException {
        Path pdf = tempDir.resolve("sample-cjk.pdf");
        try (var document = new PdfDocument(new PdfWriter(pdf.toFile()))) {
            PdfFont cjkFont = PdfFontFactory.createFont("STSong-Light", "UniGB-UCS2-H");
            var page = document.addNewPage(PageSize.A4);
            new PdfCanvas(page)
                    .beginText()
                    .setFontAndSize(cjkFont, 12f)
                    .moveText(72f, 700f)
                    .showText("中文测试")
                    .endText();
        }

        var result = new PdfContentStreamExtractor(newInspection()).extract(pdf);

        var textEvents = result.pages().getFirst().events().stream()
                .filter(PdfContentStreamExtractor.TextEvent.class::isInstance)
                .map(PdfContentStreamExtractor.TextEvent.class::cast)
                .toList();
        assertThat(textEvents).hasSize(1);
        assertThat(textEvents.getFirst().text()).isEqualTo("中文测试");
    }

    private Path createTwoPageSamplePdf() throws IOException {
        Path target = tempDir.resolve("sample-stream.pdf");
        try (var document = new PdfDocument(new PdfWriter(target.toFile()))) {
            PdfFont font = PdfFontFactory.createFont(StandardFonts.HELVETICA);

            var page1 = document.addNewPage(PageSize.A4);
            var canvas1 = new PdfCanvas(page1);
            canvas1.beginText()
                    .setFontAndSize(font, 12f)
                    .moveText(72f, 700f)
                    .showText("  Alpha  ")
                    .moveText(0f, -24f)
                    .showText("Beta")
                    .endText();

            PdfStream imageStream = new PdfStream(new byte[2 * 2 * 3]);
            imageStream.put(PdfName.Type, PdfName.XObject);
            imageStream.put(PdfName.Subtype, PdfName.Image);
            imageStream.put(PdfName.Width, new PdfNumber(2));
            imageStream.put(PdfName.Height, new PdfNumber(2));
            imageStream.put(PdfName.ColorSpace, PdfName.DeviceRGB);
            imageStream.put(PdfName.BitsPerComponent, new PdfNumber(8));
            canvas1.addXObjectFittedIntoRectangle(new PdfImageXObject(imageStream), new Rectangle(400f, 100f, 120f, 80f));

            var page2 = document.addNewPage(PageSize.A4);
            var canvas2 = new PdfCanvas(page2);
            canvas2.beginText()
                    .setFontAndSize(font, 12f)
                    .moveText(72f, 700f)
                    .showText("Gamma")
                    .endText();
        }
        return target;
    }
}
