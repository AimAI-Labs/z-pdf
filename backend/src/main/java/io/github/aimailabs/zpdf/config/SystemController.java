package io.github.aimailabs.zpdf.config;

import java.time.Instant;
import java.util.Map;

import io.github.aimailabs.zpdf.signing.SigningConfiguration;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 探活与能力开关端点，用于验证前后端 /api 代理与当前无状态引擎能力状态。
 */
@RestController
@RequestMapping("/api/v1/system")
public class SystemController {

	private final WorkbenchProperties properties;
	private final SigningConfiguration signing;

	public SystemController(WorkbenchProperties properties, SigningConfiguration signing) {
		this.properties = properties;
		this.signing = signing;
	}

	@GetMapping("/health")
	public Map<String, Object> health() {
		var gateway = signing.activeGateway();
		return Map.of(
				"status", "UP",
				"service", "zpdf-core",
				"timestamp", Instant.now().toString(),
				"features", Map.of(
						"writeEnabled", properties.features().writeEnabled(),
						"signingEnabled", gateway != null,
						"acceptsPlacement", gateway != null && gateway.acceptsPlacement()
				)
		);
	}
}
