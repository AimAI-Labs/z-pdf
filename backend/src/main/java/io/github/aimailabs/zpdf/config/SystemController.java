package io.github.aimailabs.zpdf.config;

import java.security.Principal;
import java.time.Instant;
import java.util.Map;

import io.github.aimailabs.zpdf.signing.SigningConfiguration;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 脚手架探活端点，用于验证前后端 /api 代理与单 JAR 路由联通性。
 */
@RestController
@RequestMapping("/api/v1/system")
public class SystemController {

	private final WorkbenchProperties properties;
	private final SigningConfiguration signing;
	private final SecurityConfig.IdentityMode identityMode;

	public SystemController(WorkbenchProperties properties, SigningConfiguration signing,
			SecurityConfig.IdentityMode identityMode) {
		this.properties = properties;
		this.signing = signing;
		this.identityMode = identityMode;
	}

	@GetMapping("/session")
	public Map<String, String> session(Principal principal, CsrfToken token) {
		return Map.of("username", principal.getName(), "csrfHeader", token.getHeaderName(), "csrfToken", token.getToken());
	}

	@GetMapping("/health")
	public Map<String, Object> health() {
		return Map.of(
				"status", "UP",
				"service", "zpdf-core",
				"timestamp", Instant.now().toString(),
				"identityMode", identityMode.name(),
				"features", Map.of(
						"writeEnabled", properties.features().writeEnabled(),
						"signingEnabled", signing.activeGateway() != null
				)
		);
	}
}
