package io.github.aimailabs.zpdf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import com.itextpdf.forms.PdfAcroForm;
import com.itextpdf.forms.fields.CheckBoxFormFieldBuilder;
import com.itextpdf.forms.fields.PdfSignatureFormField;
import com.itextpdf.forms.fields.PdfTextFormField;
import com.itextpdf.forms.fields.SignatureFormFieldBuilder;
import com.itextpdf.forms.fields.TextFormFieldBuilder;
import com.itextpdf.forms.fields.properties.CheckBoxType;
import com.itextpdf.io.font.constants.StandardFonts;
import com.itextpdf.kernel.font.PdfFontFactory;
import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.PdfArray;
import com.itextpdf.kernel.pdf.PdfDictionary;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfName;
import com.itextpdf.kernel.pdf.PdfNumber;
import com.itextpdf.kernel.pdf.canvas.PdfCanvas;
import com.itextpdf.kernel.pdf.xobject.PdfFormXObject;
import com.itextpdf.kernel.pdf.PdfWriter;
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
class ZpdfCoreApplicationTests {

	@TempDir
	static Path tempRoot;

	@DynamicPropertySource
	static void configureTempWorkspace(DynamicPropertyRegistry registry) {
		registry.add("app.temp.dir", () -> tempRoot.resolve("work").toAbsolutePath().toString());
		registry.add("app.cache.dir", () -> tempRoot.resolve("cache").toAbsolutePath().toString());
		registry.add("app.features.write-enabled", () -> "true");
		registry.add("app.features.signing-enabled", () -> "false");
		registry.add("app.signing.provider", () -> "");
	}

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private PdfTempWorkspace tempWorkspace;

	@Test
	void healthAndReadinessWorkWithoutDatabase() throws Exception {
		mockMvc.perform(get("/api/v1/system/health"))
				.andExpect(status().isOk())
				.andExpect(header().string("Content-Security-Policy", containsString("default-src 'self'")))
				.andExpect(jsonPath("$.status").value("UP"))
				.andExpect(jsonPath("$.service").value("zpdf-core"))
				.andExpect(jsonPath("$.features.writeEnabled").value(true))
				.andExpect(jsonPath("$.features.signingEnabled").value(false))
				.andExpect(jsonPath("$.features.acceptsPlacement").value(false))
				.andExpect(jsonPath("$.features.cacheEnabled").value(true))
				.andExpect(jsonPath("$.features.cacheTtlSeconds").value(86400));

		mockMvc.perform(get("/actuator/health/readiness"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("UP"));

		mockMvc.perform(get("/api/v1/documents"))
				.andExpect(status().isNotFound());
	}

	@Test
	void inspectAndEditAcroFormRoundTripWithoutLeavingTempFiles() throws Exception {
		byte[] acroForm = sampleAcroForm();
		var upload = new MockMultipartFile("file", "report.pdf", MediaType.APPLICATION_PDF_VALUE, acroForm);

		mockMvc.perform(multipart("/api/v1/pdf/inspect").file(upload))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.name").value("report.pdf"))
				.andExpect(jsonPath("$.format").value("ACROFORM"))
				.andExpect(jsonPath("$.pageCount").value(1))
				.andExpect(jsonPath("$.hasSignature").value(false))
				.andExpect(jsonPath("$.editable").value(true))
				.andExpect(jsonPath("$.fields", hasSize(2)))
				.andExpect(jsonPath("$.capabilities.canEdit").value(true))
				.andExpect(jsonPath("$.capabilities.canSign").value(false));

		String changesJson = """
				{
				  "changes": [
				    { "fullName": "title", "value": "Updated Report" },
				    { "fullName": "approved", "value": true }
				  ]
				}
				""";
		byte[] editedBytes = mockMvc.perform(multipart("/api/v1/pdf/edit")
						.file(upload)
						.part(new MockPart("changes", changesJson.getBytes(StandardCharsets.UTF_8))))
				.andExpect(status().isOk())
				.andExpect(content().contentType(MediaType.APPLICATION_PDF))
				.andExpect(header().exists("X-Pdf-Sha256"))
				.andExpect(header().string("X-Pdf-Page-Count", "1"))
				.andReturn()
				.getResponse()
				.getContentAsByteArray();

		var editedUpload = new MockMultipartFile("file", "report-edited.pdf", MediaType.APPLICATION_PDF_VALUE,
				editedBytes);
		mockMvc.perform(multipart("/api/v1/pdf/inspect").file(editedUpload))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.fields[?(@.fullName=='title')].value").value("Updated Report"))
				.andExpect(jsonPath("$.fields[?(@.fullName=='approved')].value").value(true));

		assertNoResidualTempFiles();
	}

	@Test
	void plainAndInvalidPdfsReturnExpectedStatusAndErrorCodes() throws Exception {
		var plain = new MockMultipartFile("file", "plain.pdf", MediaType.APPLICATION_PDF_VALUE, samplePlainPdf());
		mockMvc.perform(multipart("/api/v1/pdf/inspect").file(plain))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.format").value("PLAIN"))
				.andExpect(jsonPath("$.editable").value(false))
				.andExpect(jsonPath("$.reason").value("PREVIEW_ONLY"));

		mockMvc.perform(multipart("/api/v1/pdf/edit")
						.file(plain)
						.part(new MockPart("changes",
								"{\"changes\":[{\"fullName\":\"title\",\"value\":\"X\"}]}"
										.getBytes(StandardCharsets.UTF_8))))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("DOCUMENT_READ_ONLY"));

		var broken = new MockMultipartFile("file", "broken.pdf", MediaType.APPLICATION_PDF_VALUE,
				"not-a-pdf".getBytes(StandardCharsets.UTF_8));
		mockMvc.perform(multipart("/api/v1/pdf/inspect").file(broken))
				.andExpect(status().isUnprocessableContent())
				.andExpect(jsonPath("$.code").value("PDF_INVALID"));

		assertNoResidualTempFiles();
	}

	@Test
	void verifyAndDisabledSignEndpointsBehaveAsExpected() throws Exception {
		var unsigned = new MockMultipartFile("file", "plain.pdf", MediaType.APPLICATION_PDF_VALUE, samplePlainPdf());
		mockMvc.perform(multipart("/api/v1/pdf/verify").file(unsigned))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.hasSignature").value(false))
				.andExpect(jsonPath("$.state").value("UNSIGNED"));

		var signatureMarker = new MockMultipartFile(
				"file", "signature-marker.pdf", MediaType.APPLICATION_PDF_VALUE, sampleSignatureMarkerPdf());
		mockMvc.perform(multipart("/api/v1/pdf/verify").file(signatureMarker))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.hasSignature").value(true))
				.andExpect(jsonPath("$.mode").value("LOCAL"))
				.andExpect(jsonPath("$.state").value("SIGNATURE_DETECTED"))
				.andExpect(jsonPath("$.signatures", hasSize(0)));

		mockMvc.perform(multipart("/api/v1/pdf/sign").file(unsigned))
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.code").value("SIGNING_DISABLED"));

		assertNoResidualTempFiles();
	}

	@Test
	void streamEndpointExtractsEventsAndContentStreamWithoutLeavingTempFiles() throws Exception {
		var sample = new MockMultipartFile("file", "contract.pdf", MediaType.APPLICATION_PDF_VALUE,
				sampleTextStreamPdf());
		mockMvc.perform(multipart("/api/v1/pdf/stream").file(sample))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.sha256").isNotEmpty())
				.andExpect(jsonPath("$.pageCount").value(1))
				.andExpect(jsonPath("$.totalEvents").value(1))
				.andExpect(jsonPath("$.eventsTruncated").value(false))
				.andExpect(jsonPath("$.pages", hasSize(1)))
				.andExpect(jsonPath("$.pages[0].pageNumber").value(1))
				.andExpect(jsonPath("$.pages[0].events[0].type").value("TEXT"))
				.andExpect(jsonPath("$.pages[0].events[0].text").value("Party A Stamp"))
				.andExpect(jsonPath("$.pages[0].events[0].baseline.x").isNumber())
				.andExpect(jsonPath("$.pages[0].contentStream", containsString("BT")));

		var broken = new MockMultipartFile("file", "broken.pdf", MediaType.APPLICATION_PDF_VALUE,
				"not-a-pdf".getBytes(StandardCharsets.UTF_8));
		mockMvc.perform(multipart("/api/v1/pdf/stream").file(broken))
				.andExpect(status().isUnprocessableContent())
				.andExpect(jsonPath("$.code").value("PDF_INVALID"));

		var encrypted = new MockMultipartFile("file", "encrypted.pdf", MediaType.APPLICATION_PDF_VALUE,
				sampleEncryptedPdf());
		mockMvc.perform(multipart("/api/v1/pdf/stream").file(encrypted))
				.andExpect(status().isUnprocessableContent())
				.andExpect(jsonPath("$.code").value("PDF_ENCRYPTED"));

		assertNoResidualTempFiles();
	}

	private void assertNoResidualTempFiles() throws Exception {
		try (var entries = Files.list(tempWorkspace.root())) {
			assertThat(entries.toList()).isEmpty();
		}
	}

	static byte[] sampleAcroForm() throws Exception {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (PdfDocument document = new PdfDocument(new PdfWriter(out))) {
			var page = document.addNewPage();
			PdfAcroForm form = PdfAcroForm.getAcroForm(document, true);
			PdfTextFormField title = new TextFormFieldBuilder(document, "title")
					.setWidgetRectangle(new Rectangle(72, 700, 200, 24))
					.createText();
			title.setValue("Initial");
			form.addField(title, page);

			var approved = new CheckBoxFormFieldBuilder(document, "approved")
					.setWidgetRectangle(new Rectangle(72, 650, 18, 18))
					.createCheckBox();
			approved.setCheckType(CheckBoxType.CHECK);
			form.addField(approved, page);
			var widget = approved.getFirstFormAnnotation().getPdfObject();
			var ap = new PdfDictionary();
			var normal = new PdfDictionary();
			normal.put(PdfName.OFF, new PdfFormXObject(new Rectangle(18, 18)).getPdfObject());
			normal.put(new PdfName("Yes"), new PdfFormXObject(new Rectangle(18, 18)).getPdfObject());
			ap.put(PdfName.N, normal);
			widget.put(PdfName.AP, ap);
			approved.put(PdfName.V, PdfName.OFF);
			widget.put(PdfName.AS, PdfName.OFF);
		}
		return out.toByteArray();
	}

	static byte[] samplePlainPdf() throws Exception {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (PdfDocument document = new PdfDocument(new PdfWriter(out))) {
			document.addNewPage();
		}
		return out.toByteArray();
	}

	static byte[] sampleTextStreamPdf() throws Exception {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (PdfDocument document = new PdfDocument(new PdfWriter(out))) {
			var page = document.addNewPage();
			var font = PdfFontFactory.createFont(StandardFonts.HELVETICA);
			new PdfCanvas(page)
					.beginText()
					.setFontAndSize(font, 12f)
					.moveText(72f, 700f)
					.showText("Party A Stamp")
					.endText();
		}
		return out.toByteArray();
	}

	static byte[] sampleEncryptedPdf() {
		String header = "%PDF-1.4\n";
		String obj1 = "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n";
		String obj2 = "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n";
		String obj3 = "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>\nendobj\n";
		String obj4 = "4 0 obj\n<< /Filter /Standard /V 1 /R 2 /O <0000000000000000000000000000000000000000000000000000000000000000> /U <0000000000000000000000000000000000000000000000000000000000000000> /P -4 >>\nendobj\n";

		int off1 = header.length();
		int off2 = off1 + obj1.length();
		int off3 = off2 + obj2.length();
		int off4 = off3 + obj3.length();
		int xrefStart = off4 + obj4.length();

		String xref = "xref\n0 5\n"
				+ "0000000000 65535 f \n"
				+ String.format("%010d 00000 n \n", off1)
				+ String.format("%010d 00000 n \n", off2)
				+ String.format("%010d 00000 n \n", off3)
				+ String.format("%010d 00000 n \n", off4)
				+ "trailer\n<< /Size 5 /Root 1 0 R /Encrypt 4 0 R /ID [<0123456789ABCDEF> <0123456789ABCDEF>] >>\n"
				+ "startxref\n" + xrefStart + "\n%%EOF\n";

		return (header + obj1 + obj2 + obj3 + obj4 + xref).getBytes(StandardCharsets.ISO_8859_1);
	}

	static byte[] sampleSignatureMarkerPdf() throws Exception {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (PdfDocument document = new PdfDocument(new PdfWriter(out))) {
			var page = document.addNewPage();
			PdfAcroForm form = PdfAcroForm.getAcroForm(document, true);
			PdfSignatureFormField sig = new SignatureFormFieldBuilder(document, "sig1")
					.setWidgetRectangle(new Rectangle(72, 100, 140, 48))
					.createSignature();
			PdfDictionary value = new PdfDictionary();
			value.put(PdfName.Type, PdfName.Sig);
			PdfArray range = new PdfArray();
			range.add(new PdfNumber(0));
			range.add(new PdfNumber(0));
			range.add(new PdfNumber(0));
			range.add(new PdfNumber(0));
			value.put(PdfName.ByteRange, range);
			sig.put(PdfName.V, value);
			form.addField(sig, page);
		}
		return out.toByteArray();
	}
}
