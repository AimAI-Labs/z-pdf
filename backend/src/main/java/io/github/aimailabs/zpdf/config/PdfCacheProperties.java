package io.github.aimailabs.zpdf.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.cache")
public record PdfCacheProperties(
		boolean enabled,
		String dir,
		Duration ttl,
		String cleanupCron,
		long maxTotalBytes
) {
}
