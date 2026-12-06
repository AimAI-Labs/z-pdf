package io.github.aimailabs.zpdf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import io.github.aimailabs.zpdf.pdf.PdfTempWorkspace;
import org.junit.jupiter.api.Nested;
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

class SigningWorkflowTests {

	@Nested
	@SpringBootTest
	@AutoConfigureMockMvc
	class VerifiedDemoSigning {

		@TempDir
		static Path tempRoot;

		@DynamicPropertySource
		static void configure(DynamicPropertyRegistry registry) {
			registry.add("app.temp.dir", () -> tempRoot.resolve("work").toAbsolutePath().toString());
			registry.add("app.cache.dir", () -> tempRoot.resolve("cache").toAbsolutePath().toString());
			registry.add("app.features.write-enabled", () -> "true");
			registry.add("app.features.signing-enabled", () -> "true");
			registry.add("app.signing.provider", () -> "mock");
			registry.add("app.signing.mock-outcome", () -> "VERIFIED_DEMO");
		}

		@Autowired
		private MockMvc mockMvc;

		@Autowired
		private PdfTempWorkspace workspace;

		@Test
		void signWithPlacementVerifiesAndLocksResultAgainstFurtherEdits() throws Exception {
			var input = new MockMultipartFile("file", "report.pdf", MediaType.APPLICATION_PDF_VALUE,
					ZpdfCoreApplicationTests.sampleAcroForm());
			String validPlacement = """
					{"pageIndex": 0, "rect": [72, 120, 220, 180]}
					""";

			byte[] signedBytes = mockMvc.perform(multipart("/api/v1/pdf/sign")
							.file(input)
							.part(new MockPart("placement", validPlacement.getBytes(StandardCharsets.UTF_8))))
					.andExpect(status().isOk())
					.andExpect(content().contentType(MediaType.APPLICATION_PDF))
					.andExpect(header().string("X-Pdf-Signature-State", "VERIFIED"))
					.andReturn()
					.getResponse()
					.getContentAsByteArray();

			var signedFile = new MockMultipartFile("file", "report-signed.pdf", MediaType.APPLICATION_PDF_VALUE,
					signedBytes);
			mockMvc.perform(multipart("/api/v1/pdf/verify").file(signedFile))
					.andExpect(status().isOk())
					.andExpect(jsonPath("$.hasSignature").value(true))
					.andExpect(jsonPath("$.state").value("VERIFIED"));

			mockMvc.perform(multipart("/api/v1/pdf/edit")
							.file(signedFile)
							.part(new MockPart("changes",
									"{\"changes\":[{\"fullName\":\"title\",\"value\":\"Tamper\"}]}"
											.getBytes(StandardCharsets.UTF_8))))
					.andExpect(status().isConflict())
					.andExpect(jsonPath("$.code").value("DOCUMENT_READ_ONLY"));

			String outOfBounds = """
					{"pageIndex": 0, "rect": [72, 120, 9999, 180]}
					""";
			mockMvc.perform(multipart("/api/v1/pdf/sign")
							.file(input)
							.part(new MockPart("placement", outOfBounds.getBytes(StandardCharsets.UTF_8))))
					.andExpect(status().isUnprocessableContent())
					.andExpect(jsonPath("$.code").value("INVALID_SIGN_PLACEMENT"));

			try (var entries = Files.list(workspace.root())) {
				assertThat(entries.toList()).isEmpty();
			}
		}
	}

	@Nested
	@SpringBootTest
	@AutoConfigureMockMvc
	class RejectedAndUnavailableSigning {

		@TempDir
		static Path tempRoot;

		@DynamicPropertySource
		static void configure(DynamicPropertyRegistry registry) {
			registry.add("app.temp.dir", () -> tempRoot.resolve("work").toAbsolutePath().toString());
			registry.add("app.cache.dir", () -> tempRoot.resolve("cache").toAbsolutePath().toString());
			registry.add("app.features.write-enabled", () -> "true");
			registry.add("app.features.signing-enabled", () -> "true");
			registry.add("app.signing.provider", () -> "mock");
			registry.add("app.signing.mock-outcome", () -> "UNVERIFIED_RESULT");
		}

		@Autowired
		private MockMvc mockMvc;

		@Autowired
		private PdfTempWorkspace workspace;

		@Test
		void providerReturningUnsignedPdfIsRejectedByGate() throws Exception {
			var input = new MockMultipartFile("file", "report.pdf", MediaType.APPLICATION_PDF_VALUE,
					ZpdfCoreApplicationTests.sampleAcroForm());

			mockMvc.perform(multipart("/api/v1/pdf/sign").file(input))
					.andExpect(status().isBadGateway())
					.andExpect(jsonPath("$.code").value("SIGN_RESULT_INVALID"));

			try (var entries = Files.list(workspace.root())) {
				assertThat(entries.toList()).isEmpty();
			}
		}
	}
}
