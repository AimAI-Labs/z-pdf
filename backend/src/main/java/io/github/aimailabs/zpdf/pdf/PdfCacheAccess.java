package io.github.aimailabs.zpdf.pdf;

import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Browser-specific grants and display names are never persisted with shared PDF bytes. */
final class PdfCacheAccess {
    private static final int MAX_BROWSERS = 1024;
    private static final int MAX_FILES = 256;
    private final LinkedHashMap<String, LinkedHashMap<String, Grant>> browsers = new LinkedHashMap<>();

    private record Grant(Instant expiresAt, PdfCacheStore.CachedMetadata metadata) {
    }

    synchronized boolean known(String browser) {
        return browsers.containsKey(browser);
    }

    synchronized void grant(String browser, String key, Instant expiresAt) {
        var files = browsers.remove(browser);
        if (files == null) files = new LinkedHashMap<>();
        Grant previous = files.remove(key);
        files.put(key, new Grant(expiresAt, previous != null && previous.expiresAt().isAfter(Instant.now())
                ? previous.metadata() : null));
        if (files.size() > MAX_FILES) files.pollFirstEntry();
        browsers.put(browser, files);
        if (browsers.size() > MAX_BROWSERS) browsers.pollFirstEntry();
    }

    synchronized boolean authorized(String browser, String key) {
        var files = browsers.get(browser);
        var entry = files == null ? null : files.get(key);
        return entry != null && entry.expiresAt().isAfter(Instant.now());
    }

    synchronized void remember(String browser, PdfCacheStore.CachedMetadata metadata) {
        var files = browsers.get(browser);
        if (files != null) {
            files.computeIfPresent(metadata.sha256(), (key, old) -> new Grant(old.expiresAt(), metadata));
        }
    }

    synchronized List<PdfCacheStore.CachedMetadata> recent(String browser, Integer limit) {
        var files = browsers.get(browser);
        if (files == null) return List.of();
        Instant now = Instant.now();
        var stream = files.values().stream().filter(entry -> entry.expiresAt().isAfter(now))
                .map(Grant::metadata).filter(Objects::nonNull)
                .sorted(Comparator.comparing(PdfCacheStore.CachedMetadata::parsedAt).reversed());
        if (limit != null && limit > 0) {
            stream = stream.limit(limit);
        }
        return stream.toList();
    }

    synchronized Optional<PdfCacheStore.CachedMetadata> metadata(String browser, String key) {
        var files = browsers.get(browser);
        var entry = files == null ? null : files.get(key);
        if (entry == null || !entry.expiresAt().isAfter(Instant.now())) {
            return Optional.empty();
        }
        return Optional.ofNullable(entry.metadata());
    }

    synchronized void revoke(String key) {
        browsers.values().forEach(files -> files.remove(key));
    }

    synchronized boolean revoke(String browser, String key) {
        if (browser == null || key == null) {
            return false;
        }
        var files = browsers.get(browser);
        if (files == null) {
            return false;
        }
        Grant removed = files.remove(key);
        if (files.isEmpty()) {
            browsers.remove(browser);
        }
        return removed != null && removed.expiresAt().isAfter(Instant.now());
    }

    synchronized List<String> clear(String browser) {
        if (browser == null) {
            return List.of();
        }
        var files = browsers.remove(browser);
        if (files == null) {
            return List.of();
        }
        Instant now = Instant.now();
        return files.entrySet().stream()
                .filter(entry -> entry.getValue().expiresAt().isAfter(now))
                .map(Map.Entry::getKey)
                .toList();
    }

    synchronized boolean hasAnyAuthorization(String key) {
        if (key == null) {
            return false;
        }
        Instant now = Instant.now();
        for (var files : browsers.values()) {
            Grant entry = files.get(key);
            if (entry != null && entry.expiresAt().isAfter(now)) {
                return true;
            }
        }
        return false;
    }

    synchronized void purge(Instant now) {
        browsers.values().removeIf(files -> {
            files.values().removeIf(entry -> !entry.expiresAt().isAfter(now));
            return files.isEmpty();
        });
    }
}
