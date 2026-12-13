package io.github.aimailabs.zpdf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.itextpdf.forms.PdfAcroForm;
import com.itextpdf.forms.fields.SignatureFormFieldBuilder;
import com.itextpdf.io.font.constants.StandardFonts;
import com.itextpdf.kernel.font.PdfFontFactory;
import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.PdfStream;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.kernel.pdf.StampingProperties;
import com.itextpdf.kernel.pdf.annot.PdfTextAnnotation;
import com.itextpdf.kernel.pdf.canvas.PdfCanvas;
import io.github.aimailabs.zpdf.pdf.PdfTempWorkspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockPart;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class MockStampTests {

	@TempDir
	static Path tempRoot;

	@DynamicPropertySource
	static void configure(DynamicPropertyRegistry registry) {
		registry.add("app.temp.dir", () -> tempRoot.resolve("work").toAbsolutePath().toString());
		registry.add("app.cache.dir", () -> tempRoot.resolve("cache").toAbsolutePath().toString());
		registry.add("app.features.write-enabled", () -> "true");
		registry.add("app.features.signing-enabled", () -> "false");
		registry.add("app.signing.provider", () -> "");
	}

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private PdfTempWorkspace workspace;

	@Test
	void detectsReplacedPageStreamAndMovedAnnotationWithoutCountChanges() throws Exception {
		var original = new ByteArrayOutputStream();
		try (var doc = new PdfDocument(new PdfWriter(original))) {
			var page = doc.addNewPage();
			new PdfCanvas(page).rectangle(10, 10, 20, 20).stroke();
			page.addAnnotation(new PdfTextAnnotation(new Rectangle(10, 10, 20, 20)));
		}
		byte[] bytes = original.toByteArray();
		for (int revision = 1; revision <= 2; revision++) {
			var output = new ByteArrayOutputStream();
			try (var doc = new PdfDocument(new PdfReader(new ByteArrayInputStream(bytes)),
					new PdfWriter(output), new StampingProperties().useAppendMode())) {
				var page = doc.getFirstPage();
				if (revision == 1) {
					var stream = page.getContentStream(0);
					stream.setData("30 30 20 20 re S".getBytes(StandardCharsets.US_ASCII));
					stream.setModified();
				} else {
					var note = page.getAnnotations().getFirst();
					note.setRectangle(new PdfArray(new Rectangle(100, 100, 20, 20)));
					note.getPdfObject().setModified();
				}
			}
			bytes = output.toByteArray();
		}
		var file = new MockMultipartFile("file", "updates.pdf", MediaType.APPLICATION_PDF_VALUE, bytes);
		mockMvc.perform(multipart("/api/v1/pdf/layers").file(file))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.revisionCount").value(3))
				.andExpect(jsonPath("$.revisions[1].kind").value("CONTENT_UPDATE"))
				.andExpect(jsonPath("$.revisions[2].kind").value("CONTENT_UPDATE"));
	}

	@Test
	void mockStampWithKeywordAllPagesAndCmsSignatureVerifiesLocally() throws Exception {
		byte[] twoPagePdf = twoPagePdfWithKeyword("STAMP_HERE");
		var file = new MockMultipartFile("file", "contract.pdf", MediaType.APPLICATION_PDF_VALUE, twoPagePdf);
		String options = """
				{
				  "locateMode": "KEYWORD",
				  "stampKey": "STAMP_HERE",
				  "allPage": true,
				  "attachSignature": true,
				  "sealText": "模拟合同专用章",
				  "sealSubText": "测试验证",
				  "signerName": "Mock Tester"
				}
				""";

		byte[] stamped = mockMvc.perform(multipart("/api/v1/pdf/mock-stamp")
						.file(file)
						.part(new MockPart("options", options.getBytes(StandardCharsets.UTF_8))))
				.andExpect(status().isOk())
				.andExpect(content().contentType(MediaType.APPLICATION_PDF))
				.andExpect(header().string("X-Pdf-Signature-Added", "true"))
				.andExpect(header().string("X-Pdf-Signature-State", "INTEGRITY_ONLY"))
				.andExpect(header().string("X-Pdf-Stamp-Mode", "KEYWORD"))
				.andExpect(header().string("X-Pdf-Stamp-Page", "2"))
				.andExpect(header().string("X-Pdf-Stamp-All-Pages", "true"))
				.andReturn()
				.getResponse()
				.getContentAsByteArray();

		var stampedFile = new MockMultipartFile("file", "contract-stamped.pdf", MediaType.APPLICATION_PDF_VALUE,
				stamped);
		mockMvc.perform(multipart("/api/v1/pdf/verify").file(stampedFile))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.hasSignature").value(true))
				.andExpect(jsonPath("$.state").value("INTEGRITY_ONLY"))
				.andExpect(jsonPath("$.signatures[0].integrityValid").value(true))
				.andExpect(jsonPath("$.signatures[0].coversWholeDocument").value(true))
				.andExpect(jsonPath("$.signatures[0].signerName").value("Mock Tester"));

		assertSealImageInsideAppearanceBox(stamped, 2);

		for (boolean attach : new boolean[] { false, true }) {
			String nextOptions = "{\"attachSignature\":" + attach + "}";
			mockMvc.perform(multipart("/api/v1/pdf/mock-stamp").file(stampedFile)
							.part(new MockPart("options", nextOptions.getBytes(StandardCharsets.UTF_8))))
					.andExpect(status().isOk())
					.andExpect(header().string("X-Pdf-Signature-Added", Boolean.toString(attach)))
					.andExpect(header().exists("X-Pdf-Signature-State"));
		}

		try (var entries = Files.list(workspace.root())) {
			assertThat(entries.toList()).isEmpty();
		}
	}

	@Test
	void mockStampAutoFindsUnsignedFieldAndSupportsVisualOnly() throws Exception {
		byte[] pdfWithUnsignedField = pdfWithUnsignedSignatureField("seal_slot");
		var file = new MockMultipartFile("file", "form.pdf", MediaType.APPLICATION_PDF_VALUE, pdfWithUnsignedField);
		String options = """
				{
				  "locateMode": "AUTO",
				  "attachSignature": true
				}
				""";

		byte[] stamped = mockMvc.perform(multipart("/api/v1/pdf/mock-stamp")
						.file(file)
						.part(new MockPart("options", options.getBytes(StandardCharsets.UTF_8))))
				.andExpect(status().isOk())
				.andExpect(header().string("X-Pdf-Stamp-Mode", "UNSIGNED_FIELD"))
				.andExpect(header().string("X-Pdf-Signature-State", "INTEGRITY_ONLY"))
				.andReturn()
				.getResponse()
				.getContentAsByteArray();

		var stampedFile = new MockMultipartFile("file", "form-stamped.pdf", MediaType.APPLICATION_PDF_VALUE, stamped);
		assertThat(stamped).startsWith(pdfWithUnsignedField);
		// iText appends a newline before the first incremental object.
		int firstRevisionEnd = pdfWithUnsignedField.length + 1;
		mockMvc.perform(multipart("/api/v1/pdf/layers").file(stampedFile))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.revisionCount").value(2))
				.andExpect(jsonPath("$.revisions[0].byteEnd").value(firstRevisionEnd))
				.andExpect(jsonPath("$.revisions[1].byteStart").value(firstRevisionEnd))
				.andExpect(jsonPath("$.revisions[1].byteEnd").value(stamped.length));
		var firstRevision = new MockMultipartFile("file", "form-rev1.pdf", MediaType.APPLICATION_PDF_VALUE,
				Arrays.copyOf(stamped, firstRevisionEnd));
		mockMvc.perform(multipart("/api/v1/pdf/inspect").file(firstRevision))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.hasSignature").value(false));
		mockMvc.perform(multipart("/api/v1/pdf/inspect").file(stampedFile))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.signatures[0].locateMethod").value("PREEXISTING_FIELD"));
		mockMvc.perform(multipart("/api/v1/pdf/verify").file(stampedFile))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.signatures[0].fieldName").value("seal_slot"))
				.andExpect(jsonPath("$.signatures[0].integrityValid").value(true));

		assertSealImageInsideAppearanceBox(stamped, 1);

		// 纯可视化盖章（不附带签名）
		String visualOnly = """
				{
				  "locateMode": "PLACEMENT",
				  "placement": {"pageIndex": 0, "rect": [72, 72, 182, 182]},
				  "attachSignature": false
				}
				""";
		byte[] visualStamped = mockMvc.perform(multipart("/api/v1/pdf/mock-stamp")
						.file(file)
						.part(new MockPart("options", visualOnly.getBytes(StandardCharsets.UTF_8))))
				.andExpect(status().isOk())
				.andExpect(header().string("X-Pdf-Stamp-Mode", "PLACEMENT"))
				.andExpect(header().string("X-Pdf-Signature-Added", "false"))
				.andExpect(header().doesNotExist("X-Pdf-Signature-State"))
				.andReturn()
				.getResponse()
				.getContentAsByteArray();

		try (PdfDocument doc = new PdfDocument(new PdfReader(new ByteArrayInputStream(visualStamped)))) {
			assertThat(doc.getNumberOfPages()).isEqualTo(1);
		}

		try (var entries = Files.list(workspace.root())) {
			assertThat(entries.toList()).isEmpty();
		}
	}

	private static byte[] twoPagePdfWithKeyword(String keyword) throws Exception {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (PdfDocument doc = new PdfDocument(new PdfWriter(out))) {
			var font = PdfFontFactory.createFont(StandardFonts.HELVETICA);
			var p1 = doc.addNewPage();
			new PdfCanvas(p1).beginText().setFontAndSize(font, 12).moveText(72, 700).showText("Page 1 content").endText();
			var p2 = doc.addNewPage();
			new PdfCanvas(p2).beginText().setFontAndSize(font, 12).moveText(320, 140).showText(keyword).endText();
		}
		return out.toByteArray();
	}

	private static byte[] pdfWithUnsignedSignatureField(String fieldName) throws Exception {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (PdfDocument doc = new PdfDocument(new PdfWriter(out))) {
			var page = doc.addNewPage();
			PdfAcroForm form = PdfAcroForm.getAcroForm(doc, true);
			var sig = new SignatureFormFieldBuilder(doc, fieldName)
					.setWidgetRectangle(new Rectangle(120, 120, 160, 80))
					.createSignature();
			form.addField(sig, page);
		}
		return out.toByteArray();
	}

	private static void assertSealImageInsideAppearanceBox(byte[] pdfBytes, int pageNumber) throws Exception {
		Pattern cmPattern = Pattern.compile(
				"([\\d.\\-]+)\\s+0\\s+0\\s+([\\d.\\-]+)\\s+([\\d.\\-]+)\\s+([\\d.\\-]+)\\s+cm\\s+/Im1\\s+Do");
		try (PdfDocument doc = new PdfDocument(new PdfReader(new ByteArrayInputStream(pdfBytes)))) {
			PdfArray annots = doc.getPage(pageNumber).getPdfObject().getAsArray(PdfName.Annots);
			assertThat(annots).isNotNull();
			assertThat(annots.size()).isGreaterThan(0);

			PdfDictionary sigAnnot = annots.getAsDictionary(annots.size() - 1);
			PdfStream nStream = sigAnnot.getAsDictionary(PdfName.AP).getAsStream(PdfName.N);
			PdfStream frm = nStream.getAsDictionary(PdfName.Resources)
					.getAsDictionary(PdfName.XObject)
					.getAsStream(new PdfName("FRM"));
			PdfStream n2 = frm.getAsDictionary(PdfName.Resources)
					.getAsDictionary(PdfName.XObject)
					.getAsStream(new PdfName("n2"));

			PdfArray bbox = n2.getAsArray(PdfName.BBox);
			assertThat(bbox).isNotNull();
			float bboxW = bbox.getAsNumber(2).floatValue() - bbox.getAsNumber(0).floatValue();
			float bboxH = bbox.getAsNumber(3).floatValue() - bbox.getAsNumber(1).floatValue();

			String content = new String(n2.getBytes(), StandardCharsets.ISO_8859_1);
			Matcher matcher = cmPattern.matcher(content);
			assertThat(matcher.find()).as("n2 stream should render /Im1 inside appearance: %s", content).isTrue();

			float sx = Float.parseFloat(matcher.group(1));
			float sy = Float.parseFloat(matcher.group(2));
			float tx = Float.parseFloat(matcher.group(3));
			float ty = Float.parseFloat(matcher.group(4));

			assertThat(sx).isPositive();
			assertThat(sy).isPositive();
			assertThat(tx).isGreaterThanOrEqualTo(0f);
			assertThat(ty).isGreaterThanOrEqualTo(0f);
			assertThat(tx + sx).isLessThanOrEqualTo(bboxW + 0.5f);
			assertThat(ty + sy).isLessThanOrEqualTo(bboxH + 0.5f);
		}
	}
}
