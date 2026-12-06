package io.github.aimailabs.zpdf.system;

import java.time.Instant;
import java.util.Map;

import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.github.aimailabs.zpdf.pdf.PdfCacheStore;
import io.github.aimailabs.zpdf.signing.SigningService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 探活与能力开关端点，用于验证前后端 /api 代理与当前引擎能力状态。
 */
@RestController
@RequestMapping("/api/v1/system")
public class SystemController {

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
		return Map.of(
				"status", "UP",
				"service", "zpdf-core",
				"timestamp", Instant.now().toString(),
				"features", Map.of(
						"writeEnabled", properties.features().writeEnabled(),
						"signingEnabled", signingCapabilities.enabled(),
						"acceptsPlacement", signingCapabilities.acceptsPlacement(),
						"cacheEnabled", cacheStore.isEnabled(),
						"cacheTtlSeconds", cacheStore.ttl().toSeconds()
				)
		);
	}
}
