package io.github.aimailabs.zpdf.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record WorkbenchProperties(
		Temp temp,
		Features features,
		Limits limits
) {
	public record Temp(String dir, long minFreeBytes) {
	}

	public record Features(boolean signingEnabled, boolean writeEnabled) {
	}

	public record Limits(long maxUploadBytes, int maxPages, int maxConcurrentParse, int maxConcurrentRequests,
			Duration parseTimeout) {
	}
}
