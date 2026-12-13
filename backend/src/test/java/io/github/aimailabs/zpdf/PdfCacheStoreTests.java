package io.github.aimailabs.zpdf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import com.itextpdf.forms.PdfAcroForm;
import com.itextpdf.forms.fields.TextFormFieldBuilder;
import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfWriter;
import io.github.aimailabs.zpdf.config.PdfCacheProperties;
import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.github.aimailabs.zpdf.pdf.PdfCacheStore;
import io.github.aimailabs.zpdf.pdf.PdfTempWorkspace;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.web.servlet.request.RequestPostProcessor;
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

	@BeforeEach
	void clearCacheDir() throws Exception {
		try (var files = Files.list(cacheStore.root())) {
			for (Path path : files.toList()) {
				if (Files.isRegularFile(path)) {
					Files.deleteIfExists(path);
				}
			}
		}
		cacheStore.evictExpired();
	}

	private static RequestPostProcessor remoteClient(String ip) {
		return request -> {
			request.setRemoteAddr(ip);
			request.setServerName("zpdf.example.com");
			return request;
		};
	}

	private static RequestPostProcessor proxiedLocalClient() {
		return request -> {
			request.addHeader("X-Forwarded-Proto", "https");
			return request;
		};
	}

	private static byte[] sampleAcroFormWithTitle(String defaultTitle) throws Exception {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (PdfDocument pdf = new PdfDocument(new PdfWriter(out))) {
			pdf.addNewPage();
			PdfAcroForm form = PdfAcroForm.getAcroForm(pdf, true);
			var field = new TextFormFieldBuilder(pdf, "title")
					.setWidgetRectangle(new Rectangle(50, 700, 200, 24))
					.createText();
			field.setValue(defaultTitle);
			form.addField(field);
		}
		return out.toByteArray();
	}

	@Test
	void rejectsUnlimitedCapacityWhenCachingIsEnabled() {
		var config = new PdfCacheProperties(true, tempRoot.toString(), null, "-", 0);
		var workbench = new WorkbenchProperties(new WorkbenchProperties.Temp(null, 0), null, null);
		var meters = new SimpleMeterRegistry();
		try {
			assertThatThrownBy(() -> new PdfCacheStore(config, workbench, meters, json))
					.isInstanceOf(IllegalStateException.class).hasMessageContaining("maxTotalBytes");
		} finally {
			meters.close();
		}
	}

	@Test
	void onlyRemovesStaleCacheParts() throws Exception {
		String prefix = "." + "a".repeat(64) + "-";
		String suffix = java.util.UUID.randomUUID() + ".part";
		Path pdf = cacheStore.root().resolve(prefix + suffix);
		Path meta = cacheStore.root().resolve(prefix + "meta-" + suffix);
		Path other = cacheStore.root().resolve("incoming.part");
		Path fresh = Files.createFile(cacheStore.root().resolve(prefix + java.util.UUID.randomUUID() + ".part"));
		for (Path part : List.of(pdf, meta, other)) {
			Files.setLastModifiedTime(Files.createFile(part), FileTime.from(Instant.now().minus(1, ChronoUnit.HOURS)));
		}
		cacheStore.evictExpired();
		assertThat(pdf).doesNotExist();
		assertThat(meta).doesNotExist();
		assertThat(other).exists();
		assertThat(fresh).exists();
	}

	@Test
	void previewStaysOutOfRecentUntilExplicitlyOpened() throws Exception {
		var file = new MockMultipartFile("file", "history.pdf", MediaType.APPLICATION_PDF_VALUE,
				sampleAcroFormWithTitle("History"));
		var response = mockMvc.perform(multipart("/api/v1/pdf/inspect").file(file).param("recordRecent", "false"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.cached").value(true)).andReturn().getResponse();
		String key = json.readTree(response.getContentAsString()).get("sha256").asString();
		mockMvc.perform(get("/api/v1/pdf/recent")).andExpect(jsonPath("$.items", hasSize(0)));
		mockMvc.perform(multipart("/api/v1/pdf/layers").param("cacheKey", key)).andExpect(status().isOk());
		mockMvc.perform(get("/api/v1/pdf/recent")).andExpect(jsonPath("$.items", hasSize(0)));
		mockMvc.perform(multipart("/api/v1/pdf/inspect").file(file)).andExpect(status().isOk());
		mockMvc.perform(multipart("/api/v1/pdf/inspect").file(file).param("recordRecent", "false"))
				.andExpect(status().isOk());
		mockMvc.perform(get("/api/v1/pdf/recent"))
				.andExpect(jsonPath("$.items", hasSize(1)))
				.andExpect(jsonPath("$.items[0].name").value("history.pdf"));
	}

	@Test
	void remoteAndProxiedRequestsStayScopedToBrowserSessionAndShowAllSessionEntries() throws Exception {
		RequestPostProcessor remote = remoteClient("203.0.113.10");
		RequestPostProcessor proxied = proxiedLocalClient();
		byte[] acroForm = ZpdfCoreApplicationTests.sampleAcroForm();
		var upload = new MockMultipartFile("file", "report.pdf", MediaType.APPLICATION_PDF_VALUE, acroForm);

		var inspect = mockMvc.perform(multipart("/api/v1/pdf/inspect").file(upload).with(remote))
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
		assertThat(Files.exists(cacheStore.root().resolve(originalSha + ".meta.json"))).isFalse();
		try (var tempEntries = Files.list(tempWorkspace.root())) {
			assertThat(tempEntries.toList()).isEmpty();
		}

		mockMvc.perform(multipart("/api/v1/pdf/stream")
						.with(remote)
						.cookie(browser)
						.param("cacheKey", originalSha)
						.param("filename", "report.pdf"))
				.andExpect(status().isOk())
				.andExpect(header().string("X-Pdf-Cache-Hit", "true"))
				.andExpect(jsonPath("$.cacheHit").value(true))
				.andExpect(jsonPath("$.sha256").value(originalSha));

		mockMvc.perform(get("/api/v1/pdf/recent").with(remote))
				.andExpect(jsonPath("$.items").isEmpty());
		mockMvc.perform(get("/api/v1/pdf/cache/" + originalSha).with(remote))
				.andExpect(status().isGone());
		mockMvc.perform(multipart("/api/v1/pdf/stream").with(remote).param("cacheKey", originalSha))
				.andExpect(status().isGone());

		mockMvc.perform(get("/api/v1/pdf/recent").with(proxied))
				.andExpect(jsonPath("$.items").isEmpty());
		mockMvc.perform(get("/api/v1/pdf/cache/" + originalSha).with(proxied))
				.andExpect(status().isGone());

		var other = mockMvc.perform(multipart("/api/v1/pdf/inspect")
						.with(remote)
						.file(new MockMultipartFile("file", "other.pdf", MediaType.APPLICATION_PDF_VALUE, acroForm)))
				.andExpect(status().isOk()).andReturn().getResponse().getCookie("zpdf-cache");
		mockMvc.perform(get("/api/v1/pdf/recent").with(remote).cookie(other))
				.andExpect(jsonPath("$.items[0].name").value("other.pdf"));
		mockMvc.perform(get("/api/v1/pdf/recent").with(remote).cookie(browser))
				.andExpect(jsonPath("$.items[0].name").value("report.pdf"));
		mockMvc.perform(get("/api/v1/pdf/cache/" + originalSha).with(remote).cookie(browser))
				.andExpect(status().isOk());

		String changesJson = """
				{
				  "changes": [
				    { "fullName": "title", "value": "Cached Edit" }
				  ]
				}
				""";
		var editResult = mockMvc.perform(multipart("/api/v1/pdf/edit")
						.with(remote)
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
		mockMvc.perform(get("/api/v1/pdf/cache/" + editedSha).with(remote).cookie(other))
				.andExpect(status().isGone());
		mockMvc.perform(multipart("/api/v1/pdf/inspect").with(remote).cookie(other).param("cacheKey", editedSha))
				.andExpect(status().isGone());
		assertThat(Files.isRegularFile(cacheStore.root().resolve(editedSha + ".pdf"))).isTrue();
		assertThat(Files.exists(cacheStore.root().resolve(editedSha + ".meta.json"))).isFalse();

		mockMvc.perform(multipart("/api/v1/pdf/inspect")
						.with(remote)
						.cookie(browser)
						.param("cacheKey", editedSha)
						.param("filename", "report-edited.pdf"))
				.andExpect(status().isOk())
				.andExpect(header().string("X-Pdf-Cache-Hit", "true"))
				.andExpect(jsonPath("$.cacheHit").value(true))
				.andExpect(jsonPath("$.sha256").value(editedSha))
				.andExpect(jsonPath("$.fields[?(@.fullName=='title')].value").value("Cached Edit"));

		for (int i = 0; i < 5; i++) {
			byte[] extra = sampleAcroFormWithTitle("Remote-" + i);
			mockMvc.perform(multipart("/api/v1/pdf/inspect")
							.with(remote)
							.cookie(browser)
							.file(new MockMultipartFile("file", "remote-" + i + ".pdf", MediaType.APPLICATION_PDF_VALUE, extra)))
					.andExpect(status().isOk());
		}
		mockMvc.perform(get("/api/v1/pdf/recent").with(remote).cookie(browser))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items", hasSize(7)));

		Path originalCachedPath = cacheStore.root().resolve(originalSha + ".pdf");
		Files.setLastModifiedTime(originalCachedPath,
				FileTime.from(Instant.now().minus(2, ChronoUnit.HOURS)));
		var cleanup = cacheStore.evictExpired();
		assertThat(cleanup.evicted()).isGreaterThanOrEqualTo(1);
		assertThat(Files.exists(originalCachedPath)).isFalse();

		mockMvc.perform(multipart("/api/v1/pdf/stream")
						.with(remote)
						.cookie(browser)
						.param("cacheKey", originalSha)
						.param("filename", "report.pdf"))
				.andExpect(status().isGone())
				.andExpect(jsonPath("$.code").value("PDF_CACHE_MISS"));
	}

	@Test
	void localDirectRequestsListAllUncachedAndBareCachedPdfsAndEvictSidecarMetadata() throws Exception {
		List<String> shas = new ArrayList<>();
		for (int i = 0; i < 6; i++) {
			byte[] bytes = sampleAcroFormWithTitle("LocalDoc-" + i);
			var res = mockMvc.perform(multipart("/api/v1/pdf/inspect")
							.file(new MockMultipartFile("file", "doc-" + i + ".pdf", MediaType.APPLICATION_PDF_VALUE, bytes)))
					.andExpect(status().isOk())
					.andExpect(jsonPath("$.cached").value(true))
					.andReturn()
					.getResponse();
			String sha = json.readTree(res.getContentAsString()).get("sha256").asString();
			shas.add(sha);
			assertThat(Files.isRegularFile(cacheStore.root().resolve(sha + ".pdf"))).isTrue();
			assertThat(Files.isRegularFile(cacheStore.root().resolve(sha + ".meta.json"))).isTrue();
		}

		String bareSha = shas.get(5);
		Files.deleteIfExists(cacheStore.root().resolve(bareSha + ".meta.json"));

		String orphanSha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
		Path orphanMeta = cacheStore.root().resolve(orphanSha + ".meta.json");
		Files.writeString(orphanMeta, "{\"sha256\":\"" + orphanSha + "\",\"name\":\"orphan.pdf\"}", StandardCharsets.UTF_8);

		String bareFallbackName = bareSha.substring(0, 12) + ".pdf";
		mockMvc.perform(get("/api/v1/pdf/recent"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items", hasSize(6)))
				.andExpect(jsonPath("$.items[*].name", hasItem("doc-0.pdf")))
				.andExpect(jsonPath("$.items[*].name", hasItem("doc-4.pdf")))
				.andExpect(jsonPath("$.items[*].name", not(hasItem("orphan.pdf"))))
				.andExpect(jsonPath("$.items[?(@.sha256=='" + bareSha + "')].name").value(bareFallbackName))
				.andExpect(jsonPath("$.items[?(@.sha256=='" + bareSha + "')].pageCount").value(0))
				.andExpect(jsonPath("$.items[?(@.sha256=='" + bareSha + "')].format").value(contains(nullValue())));

		mockMvc.perform(get("/api/v1/pdf/cache/" + bareSha))
				.andExpect(status().isOk())
				.andExpect(header().string("X-Pdf-Sha256", bareSha));

		mockMvc.perform(multipart("/api/v1/pdf/inspect")
						.param("cacheKey", bareSha))
				.andExpect(status().isOk())
				.andExpect(header().string("X-Pdf-Cache-Hit", "true"))
				.andExpect(jsonPath("$.cacheHit").value(true))
				.andExpect(jsonPath("$.name").value(bareFallbackName))
				.andExpect(jsonPath("$.pageCount").value(1))
				.andExpect(jsonPath("$.format").value("ACROFORM"));
		assertThat(Files.isRegularFile(cacheStore.root().resolve(bareSha + ".meta.json"))).isTrue();

		String firstSha = shas.get(0);
		mockMvc.perform(multipart("/api/v1/pdf/inspect")
						.param("cacheKey", firstSha))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.name").value("doc-0.pdf"));

		Path firstPdf = cacheStore.root().resolve(firstSha + ".pdf");
		Path firstMeta = cacheStore.root().resolve(firstSha + ".meta.json");
		Files.setLastModifiedTime(firstPdf, FileTime.from(Instant.now().minus(2, ChronoUnit.HOURS)));
		var cleanup = cacheStore.evictExpired();
		assertThat(cleanup.evicted()).isGreaterThanOrEqualTo(1);
		assertThat(Files.exists(firstPdf)).isFalse();
		assertThat(Files.exists(firstMeta)).isFalse();
		assertThat(Files.exists(orphanMeta)).isFalse();
		assertThat(Files.isRegularFile(cacheStore.root().resolve(shas.get(1) + ".pdf"))).isTrue();
		assertThat(Files.isRegularFile(cacheStore.root().resolve(shas.get(1) + ".meta.json"))).isTrue();

		mockMvc.perform(get("/api/v1/pdf/recent"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items", hasSize(5)))
				.andExpect(jsonPath("$.items[*].sha256", not(hasItem(firstSha))));
	}

	@Test
	void localDirectDeleteAndClearSkipBusyEntriesAndRemoveFiles() throws Exception {
		List<String> shas = new ArrayList<>();
		for (int i = 0; i < 3; i++) {
			byte[] bytes = sampleAcroFormWithTitle("DeleteDoc-" + i);
			var res = mockMvc.perform(multipart("/api/v1/pdf/inspect")
							.file(new MockMultipartFile("file", "del-" + i + ".pdf", MediaType.APPLICATION_PDF_VALUE, bytes)))
					.andExpect(status().isOk())
					.andReturn()
					.getResponse();
			shas.add(json.readTree(res.getContentAsString()).get("sha256").asString());
		}

		String sha0 = shas.get(0);
		String sha1 = shas.get(1);
		String sha2 = shas.get(2);

		mockMvc.perform(delete("/api/v1/pdf/cache/invalid-key"))
				.andExpect(status().isBadRequest());

		mockMvc.perform(delete("/api/v1/pdf/cache/" + sha0))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.deleted").value(true));
		assertThat(Files.exists(cacheStore.root().resolve(sha0 + ".pdf"))).isFalse();
		assertThat(Files.exists(cacheStore.root().resolve(sha0 + ".meta.json"))).isFalse();

		mockMvc.perform(delete("/api/v1/pdf/cache/" + sha0))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.deleted").value(false));

		mockMvc.perform(get("/api/v1/pdf/recent"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items", hasSize(2)))
				.andExpect(jsonPath("$.items[*].sha256", not(hasItem(sha0))));

		try (var ignored = cacheStore.acquire(sha1).orElseThrow()) {
			mockMvc.perform(delete("/api/v1/pdf/cache/" + sha1))
					.andExpect(status().isConflict())
					.andExpect(jsonPath("$.code").value("PDF_CACHE_BUSY"));
			assertThat(Files.isRegularFile(cacheStore.root().resolve(sha1 + ".pdf"))).isTrue();
			assertThat(Files.isRegularFile(cacheStore.root().resolve(sha1 + ".meta.json"))).isTrue();

			mockMvc.perform(delete("/api/v1/pdf/cache"))
					.andExpect(status().isOk())
					.andExpect(jsonPath("$.deleted").value(1))
					.andExpect(jsonPath("$.skipped").value(1));
			assertThat(Files.exists(cacheStore.root().resolve(sha2 + ".pdf"))).isFalse();
			assertThat(Files.exists(cacheStore.root().resolve(sha2 + ".meta.json"))).isFalse();
			assertThat(Files.isRegularFile(cacheStore.root().resolve(sha1 + ".pdf"))).isTrue();

			mockMvc.perform(get("/api/v1/pdf/recent"))
					.andExpect(status().isOk())
					.andExpect(jsonPath("$.items", hasSize(1)))
					.andExpect(jsonPath("$.items[0].sha256").value(sha1));
		}

		mockMvc.perform(delete("/api/v1/pdf/cache/" + sha1))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.deleted").value(true));
		assertThat(Files.exists(cacheStore.root().resolve(sha1 + ".pdf"))).isFalse();
		mockMvc.perform(get("/api/v1/pdf/recent"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items").isEmpty());
	}

	@Test
	void remoteSessionDeleteAndClearIsolateOtherSessionsAndCleanupWhenUnreferenced() throws Exception {
		RequestPostProcessor remote = remoteClient("203.0.113.10");
		byte[] sharedBytes = sampleAcroFormWithTitle("SharedRemoteDoc");
		byte[] onlyBytes = sampleAcroFormWithTitle("BrowserOnlyRemoteDoc");

		var browserRes = mockMvc.perform(multipart("/api/v1/pdf/inspect")
						.with(remote)
						.file(new MockMultipartFile("file", "browser-shared.pdf", MediaType.APPLICATION_PDF_VALUE, sharedBytes)))
				.andExpect(status().isOk())
				.andReturn()
				.getResponse();
		var browser = browserRes.getCookie("zpdf-cache");
		String sharedSha = json.readTree(browserRes.getContentAsString()).get("sha256").asString();

		var onlyRes = mockMvc.perform(multipart("/api/v1/pdf/inspect")
						.with(remote)
						.cookie(browser)
						.file(new MockMultipartFile("file", "browser-only.pdf", MediaType.APPLICATION_PDF_VALUE, onlyBytes)))
				.andExpect(status().isOk())
				.andReturn()
				.getResponse();
		String onlySha = json.readTree(onlyRes.getContentAsString()).get("sha256").asString();

		var other = mockMvc.perform(multipart("/api/v1/pdf/inspect")
						.with(remote)
						.file(new MockMultipartFile("file", "other-shared.pdf", MediaType.APPLICATION_PDF_VALUE, sharedBytes)))
				.andExpect(status().isOk())
				.andReturn()
				.getResponse()
				.getCookie("zpdf-cache");

		mockMvc.perform(delete("/api/v1/pdf/cache/" + onlySha).with(remote).cookie(browser))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.deleted").value(true));
		assertThat(Files.exists(cacheStore.root().resolve(onlySha + ".pdf"))).isFalse();

		mockMvc.perform(delete("/api/v1/pdf/cache/" + onlySha).with(remote).cookie(browser))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.deleted").value(false));

		mockMvc.perform(delete("/api/v1/pdf/cache").with(remote).cookie(browser))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.deleted").value(1))
				.andExpect(jsonPath("$.skipped").value(0));

		mockMvc.perform(get("/api/v1/pdf/recent").with(remote).cookie(browser))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items").isEmpty());
		mockMvc.perform(get("/api/v1/pdf/cache/" + sharedSha).with(remote).cookie(browser))
				.andExpect(status().isGone());

		mockMvc.perform(get("/api/v1/pdf/recent").with(remote).cookie(other))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items", hasSize(1)))
				.andExpect(jsonPath("$.items[0].name").value("other-shared.pdf"));
		mockMvc.perform(get("/api/v1/pdf/cache/" + sharedSha).with(remote).cookie(other))
				.andExpect(status().isOk());
		assertThat(Files.isRegularFile(cacheStore.root().resolve(sharedSha + ".pdf"))).isTrue();

		mockMvc.perform(delete("/api/v1/pdf/cache/" + sharedSha).with(remote).cookie(other))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.deleted").value(true));
		mockMvc.perform(get("/api/v1/pdf/recent").with(remote).cookie(other))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items").isEmpty());
		assertThat(Files.exists(cacheStore.root().resolve(sharedSha + ".pdf"))).isFalse();
	}
}
