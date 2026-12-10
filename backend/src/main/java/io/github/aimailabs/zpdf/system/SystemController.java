package io.github.aimailabs.zpdf.system;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;

import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.github.aimailabs.zpdf.error.ApiProblem;
import io.github.aimailabs.zpdf.pdf.PdfCacheStore;
import io.github.aimailabs.zpdf.signing.SigningService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 探活与能力开关端点，用于验证前后端 /api 代理与当前引擎能力状态。
 */
@RestController
@RequestMapping("/api/v1/system")
public class SystemController {
	private static final Logger log = LoggerFactory.getLogger(SystemController.class);

	private final WorkbenchProperties properties;
	private final SigningService signing;
	private final PdfCacheStore cacheStore;

	public SystemController(WorkbenchProperties properties, SigningService signing, PdfCacheStore cacheStore) {
		this.properties = properties;
		this.signing = signing;
		this.cacheStore = cacheStore;
	}

	@GetMapping("/health")
	public Map<String, Object> health() {
		var signingCapabilities = signing.capabilities();
		boolean canOpenCacheDir = isWindows() && cacheStore.isEnabled() && cacheStore.root() != null;
		return Map.of(
				"status", "UP",
				"service", "zpdf-core",
				"timestamp", Instant.now().toString(),
				"features", Map.of(
						"writeEnabled", properties.features().writeEnabled(),
						"signingEnabled", signingCapabilities.enabled(),
						"acceptsPlacement", signingCapabilities.acceptsPlacement(),
						"cacheEnabled", cacheStore.isEnabled(),
						"cacheTtlSeconds", cacheStore.ttl().toSeconds(),
						"canOpenCacheDir", canOpenCacheDir
				)
		);
	}

	@PostMapping("/cache-dir/open")
	public Map<String, Object> openCacheDir(HttpServletRequest request) throws IOException {
		if (!isWindows()) {
			throw new ApiProblem(HttpStatus.NOT_IMPLEMENTED, "UNSUPPORTED_OS",
					"Opening cache directory is only supported on Windows.");
		}
		if (!isLoopback(request.getRemoteAddr())) {
			throw new ApiProblem(HttpStatus.FORBIDDEN, "LOCAL_ACCESS_ONLY",
					"Opening cache directory is restricted to local loopback requests.");
		}
		if (!cacheStore.isEnabled() || cacheStore.root() == null) {
			throw new ApiProblem(HttpStatus.CONFLICT, "CACHE_DISABLED",
					"PDF disk cache is not enabled.");
		}
		Path root = cacheStore.root().toAbsolutePath().normalize();
		Files.createDirectories(root);
		new ProcessBuilder("explorer.exe", root.toString()).start();
		log.info("cache_dir_open result=SUCCEEDED");
		return Map.of("opened", true);
	}

	private static boolean isWindows() {
		return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
	}

	private static boolean isLoopback(String remoteAddr) {
		if (remoteAddr == null || remoteAddr.isBlank()) {
			return false;
		}
		try {
			return InetAddress.getByName(remoteAddr.strip()).isLoopbackAddress();
		} catch (UnknownHostException ignored) {
			return false;
		}
	}
}
