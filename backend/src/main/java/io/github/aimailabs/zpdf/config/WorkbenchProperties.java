package io.github.aimailabs.zpdf.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record WorkbenchProperties(
		Storage storage,
		Features features,
		Limits limits
) {
	public record Storage(String dir) {
	}

	public record Features(boolean signingEnabled, boolean writeEnabled) {
	}

	public record Limits(long maxUploadBytes, int maxPages, int maxConcurrentParse) {
	}
}
