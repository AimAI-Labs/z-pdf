package io.github.aimailabs.zpdf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import io.github.aimailabs.zpdf.pdf.PdfCacheStore;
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
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class PdfCacheStoreTests {

	@TempDir
	static Path tempRoot;

	@DynamicPropertySource
	static void configure(DynamicPropertyRegistry registry) {
		registry.add("app.temp.dir", () -> tempRoot.resolve("work").toAbsolutePath().toString());
		registry.add("app.cache.dir", () -> tempRoot.resolve("cache").toAbsolutePath().toString());
		registry.add("app.cache.enabled", () -> "true");
		registry.add("app.cache.ttl", () -> "1h");
		registry.add("app.cache.cleanup-cron", () -> "-");
		registry.add("app.features.write-enabled", () -> "true");
		registry.add("app.features.signing-enabled", () -> "false");
		registry.add("app.signing.provider", () -> "");
	}

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private PdfCacheStore cacheStore;

	@Autowired
	private PdfTempWorkspace tempWorkspace;

	@Autowired
	private ObjectMapper json;

	@Test
	void cachesUploadedAndEditedPdfsReusesByCacheKeyAndEvictsExpiredEntries() throws Exception {
		byte[] acroForm = ZpdfCoreApplicationTests.sampleAcroForm();
		var upload = new MockMultipartFile("file", "report.pdf", MediaType.APPLICATION_PDF_VALUE, acroForm);

		var inspect = mockMvc.perform(multipart("/api/v1/pdf/inspect").file(upload))
				.andExpect(status().isOk())
				.andExpect(header().string("X-Pdf-Cache-Hit", "false"))
				.andExpect(jsonPath("$.cached").value(true))
				.andExpect(jsonPath("$.cacheHit").value(false))
				.andExpect(jsonPath("$.sha256").isNotEmpty())
				.andReturn()
				.getResponse();
		var browser = inspect.getCookie("zpdf-cache");
		assertThat(browser).isNotNull();
		assertThat(browser.isHttpOnly()).isTrue();
		String inspectBody = inspect.getContentAsString();
		String originalSha = json.readTree(inspectBody).get("sha256").asString();
		assertThat(Files.isRegularFile(cacheStore.root().resolve(originalSha + ".pdf"))).isTrue();
		try (var tempEntries = Files.list(tempWorkspace.root())) {
			assertThat(tempEntries.toList()).isEmpty();
		}

		mockMvc.perform(multipart("/api/v1/pdf/stream")
						.cookie(browser)
						.param("cacheKey", originalSha)
						.param("filename", "report.pdf"))
				.andExpect(status().isOk())
				.andExpect(header().string("X-Pdf-Cache-Hit", "true"))
				.andExpect(jsonPath("$.cacheHit").value(true))
				.andExpect(jsonPath("$.sha256").value(originalSha));

		mockMvc.perform(get("/api/v1/pdf/recent"))
				.andExpect(jsonPath("$.items").isEmpty());
		mockMvc.perform(get("/api/v1/pdf/cache/" + originalSha))
				.andExpect(status().isGone());
		mockMvc.perform(multipart("/api/v1/pdf/stream").param("cacheKey", originalSha))
				.andExpect(status().isGone());
		var other = mockMvc.perform(multipart("/api/v1/pdf/inspect")
						.file(new MockMultipartFile("file", "other.pdf", MediaType.APPLICATION_PDF_VALUE, acroForm)))
				.andExpect(status().isOk()).andReturn().getResponse().getCookie("zpdf-cache");
		mockMvc.perform(get("/api/v1/pdf/recent").cookie(other))
				.andExpect(jsonPath("$.items[0].name").value("other.pdf"));
		mockMvc.perform(get("/api/v1/pdf/recent").cookie(browser))
				.andExpect(jsonPath("$.items[0].name").value("report.pdf"));
		mockMvc.perform(get("/api/v1/pdf/cache/" + originalSha).cookie(browser))
				.andExpect(status().isOk());

		String changesJson = """
				{
				  "changes": [
				    { "fullName": "title", "value": "Cached Edit" }
				  ]
				}
				""";
		var editResult = mockMvc.perform(multipart("/api/v1/pdf/edit")
						.cookie(browser)
						.param("cacheKey", originalSha)
						.param("filename", "report.pdf")
						.part(new MockPart("changes", changesJson.getBytes(StandardCharsets.UTF_8))))
				.andExpect(status().isOk())
				.andExpect(header().string("X-Pdf-Cached", "true"))
				.andExpect(header().string("X-Pdf-Cache-Hit", "true"))
				.andExpect(header().exists("X-Pdf-Sha256"))
				.andReturn()
				.getResponse();
		String editedSha = editResult.getHeader("X-Pdf-Sha256");
		assertThat(editedSha).isNotBlank();
		mockMvc.perform(get("/api/v1/pdf/cache/" + editedSha).cookie(other))
				.andExpect(status().isGone());
		mockMvc.perform(multipart("/api/v1/pdf/inspect").cookie(other).param("cacheKey", editedSha))
				.andExpect(status().isGone());
		assertThat(Files.isRegularFile(cacheStore.root().resolve(editedSha + ".pdf"))).isTrue();

		mockMvc.perform(multipart("/api/v1/pdf/inspect")
						.cookie(browser)
						.param("cacheKey", editedSha)
						.param("filename", "report-edited.pdf"))
				.andExpect(status().isOk())
				.andExpect(header().string("X-Pdf-Cache-Hit", "true"))
				.andExpect(jsonPath("$.cacheHit").value(true))
				.andExpect(jsonPath("$.sha256").value(editedSha))
				.andExpect(jsonPath("$.fields[?(@.fullName=='title')].value").value("Cached Edit"));

		Path originalCachedPath = cacheStore.root().resolve(originalSha + ".pdf");
		Files.setLastModifiedTime(originalCachedPath,
				FileTime.from(Instant.now().minus(2, ChronoUnit.HOURS)));
		var cleanup = cacheStore.evictExpired();
		assertThat(cleanup.evicted()).isGreaterThanOrEqualTo(1);
		assertThat(Files.exists(originalCachedPath)).isFalse();

		mockMvc.perform(multipart("/api/v1/pdf/stream")
						.cookie(browser)
						.param("cacheKey", originalSha)
						.param("filename", "report.pdf"))
				.andExpect(status().isGone())
				.andExpect(jsonPath("$.code").value("PDF_CACHE_MISS"));
	}
}
