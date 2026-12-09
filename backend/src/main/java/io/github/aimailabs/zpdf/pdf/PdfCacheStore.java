package io.github.aimailabs.zpdf.pdf;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

import io.github.aimailabs.zpdf.config.PdfCacheProperties;
import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * 服务端本地磁盘 PDF 缓存：按内容 SHA-256 去重存储，支持 TTL 滑动过期、容量上限淘汰与 Cron 定时清理。
 */
@Component
public class PdfCacheStore {
    private static final Logger log = LoggerFactory.getLogger(PdfCacheStore.class);
    private static final Duration DEFAULT_TTL = Duration.ofHours(24);
    private static final Duration STALE_PART_AGE = Duration.ofMinutes(10);
    private static final String META_SUFFIX = ".meta.json";
    private static final Pattern SHA256_PATTERN = Pattern.compile("^[0-9a-f]{64}$");
    private static final int KEY_LOCKS = 64;

    private final boolean enabled;
    private final Path root;
    private final Duration ttl;
    private final long maxTotalBytes;
    private final long minFreeBytes;
    private final ObjectMapper objectMapper;
    private final Object[] keyLocks = new Object[KEY_LOCKS];
    private final ConcurrentHashMap<String, Integer> activeLeases = new ConcurrentHashMap<>();
    private final AtomicLong cachedEntries = new AtomicLong();
    private final AtomicLong cachedBytes = new AtomicLong();
    private final Counter hits;
    private final Counter misses;
    private final Counter evictions;

    public PdfCacheStore(PdfCacheProperties cacheProperties, WorkbenchProperties workbenchProperties,
            MeterRegistry meters, ObjectMapper objectMapper) throws IOException {
        this.objectMapper = Objects.requireNonNull(objectMapper, "ObjectMapper is required");
        for (int i = 0; i < KEY_LOCKS; i++) {
            keyLocks[i] = new Object();
        }
        this.enabled = cacheProperties.enabled();
        Duration configuredTtl = cacheProperties.ttl();
        this.ttl = configuredTtl == null ? DEFAULT_TTL : configuredTtl;
        if (this.ttl.isNegative()) {
            throw new IllegalStateException("PDF cache TTL must not be negative");
        }
        this.maxTotalBytes = cacheProperties.maxTotalBytes();
        if (this.maxTotalBytes < 0) {
            throw new IllegalStateException("PDF cache maxTotalBytes must not be negative");
        }
        this.minFreeBytes = workbenchProperties.temp().minFreeBytes();
        if (this.minFreeBytes < 0) {
            throw new IllegalStateException("PDF cache reserve bytes must not be negative");
        }

        meters.gauge("zpdf.pdf.cache.entries", cachedEntries, AtomicLong::get);
        meters.gauge("zpdf.pdf.cache.bytes", cachedBytes, AtomicLong::get);
        this.hits = meters.counter("zpdf.pdf.cache.hits");
        this.misses = meters.counter("zpdf.pdf.cache.misses");
        this.evictions = meters.counter("zpdf.pdf.cache.evictions");

        if (this.enabled) {
            String configuredDir = cacheProperties.dir();
            Path base = (configuredDir == null || configuredDir.isBlank())
                    ? Path.of(System.getProperty("java.io.tmpdir"), "zpdf-cache")
                    : Path.of(configuredDir);
            try {
                this.root = Files.createDirectories(base.toAbsolutePath().normalize()).toRealPath();
                if (!accessible()) {
                    throw new IOException("Cache directory unavailable");
                }
            } catch (IOException | IllegalArgumentException e) {
                throw new IOException("PDF cache store must use a writable directory", e);
            }
            evictExpired();
            log.info("pdf_cache_store enabled=true root={} ttlSeconds={} maxTotalBytes={}",
                    root, ttl.toSeconds(), maxTotalBytes);
        } else {
            this.root = null;
            log.info("pdf_cache_store enabled=false");
        }
    }

    public static boolean isValidKey(String key) {
        return key != null && SHA256_PATTERN.matcher(key).matches();
    }

    public boolean isEnabled() {
        return enabled;
    }

    public Duration ttl() {
        return ttl;
    }

    public Path root() {
        return root;
    }

    public boolean put(PdfTempWorkspace.Captured captured) {
        if (!enabled || ttl.isZero() || captured == null || !isValidKey(captured.sha256())) {
            return false;
        }
        if (maxTotalBytes > 0 && captured.size() > maxTotalBytes) {
            log.warn("pdf_cache action=PUT result=SKIPPED reason=EXCEEDS_MAX_TOTAL_BYTES bytes={} maxTotalBytes={}",
                    captured.size(), maxTotalBytes);
            return false;
        }

        String key = captured.sha256();
        Path target = targetPath(key);
        synchronized (lockFor(key)) {
            if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                touchQuietly(target);
                return true;
            }
        }

        try {
            if (!ensureCapacity(captured.size())) {
                return false;
            }
        } catch (IOException | RuntimeException e) {
            log.warn("pdf_cache action=PUT result=FAILED keyPrefix={} type={}",
                    key.substring(0, 8), e.getClass().getSimpleName());
            return false;
        }

        synchronized (lockFor(key)) {
            try {
                if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                    touchQuietly(target);
                    return true;
                }
                Path part = root.resolve("." + key + "-" + UUID.randomUUID() + ".part");
                try {
                    try (var in = Files.newInputStream(captured.path());
                         var out = Files.newOutputStream(part)) {
                        in.transferTo(out);
                    }
                    touchQuietly(part);
                    moveReplacing(part, target);
                    refreshStats();
                    return true;
                } finally {
                    Files.deleteIfExists(part);
                }
            } catch (IOException | RuntimeException e) {
                log.warn("pdf_cache action=PUT result=FAILED keyPrefix={} type={}",
                        key.substring(0, 8), e.getClass().getSimpleName());
                return false;
            }
        }
    }

    public void saveMetadata(CachedMetadata metadata) {
        if (!enabled || ttl.isZero() || root == null || metadata == null || !isValidKey(metadata.sha256())) {
            return;
        }
        String key = metadata.sha256();
        Path target = targetPath(key);
        Path metaTarget = metaPath(key);
        synchronized (lockFor(key)) {
            if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                return;
            }
            Path part = root.resolve("." + key + "-meta-" + UUID.randomUUID() + ".part");
            try {
                byte[] json = objectMapper.writeValueAsBytes(metadata);
                Files.write(part, json);
                moveReplacing(part, metaTarget);
            } catch (IOException | RuntimeException e) {
                log.warn("pdf_cache action=META_PUT result=FAILED keyPrefix={} type={}",
                        key.substring(0, 8), e.getClass().getSimpleName());
            } finally {
                try {
                    Files.deleteIfExists(part);
                } catch (IOException ignored) {
                    // Best-effort temp cleanup.
                }
            }
        }
    }

    public Optional<CachedMetadata> readMetadata(String sha256) {
        if (!enabled || ttl.isZero() || root == null || !isValidKey(sha256)) {
            return Optional.empty();
        }
        Path metaFile = metaPath(sha256);
        synchronized (lockFor(sha256)) {
            try {
                if (!Files.isRegularFile(metaFile, LinkOption.NOFOLLOW_LINKS)) {
                    return Optional.empty();
                }
                CachedMetadata meta = objectMapper.readValue(Files.readAllBytes(metaFile), CachedMetadata.class);
                if (meta == null || !sha256.equals(meta.sha256())
                        || meta.name() == null || meta.name().isBlank()) {
                    return Optional.empty();
                }
                return Optional.of(meta);
            } catch (IOException | RuntimeException e) {
                return Optional.empty();
            }
        }
    }

    public List<CachedMetadata> listRecent(int limit) {
        if (!enabled || ttl.isZero() || root == null || limit <= 0) {
            return List.of();
        }
        Instant now = Instant.now();
        List<RecentCandidate> candidates = new ArrayList<>();
        try (var stream = Files.list(root)) {
            for (Path entry : stream.toList()) {
                if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                String key = extractMetaKey(entry.getFileName().toString());
                if (key == null) {
                    continue;
                }
                synchronized (lockFor(key)) {
                    try {
                        Path pdfPath = targetPath(key);
                        if (!Files.isRegularFile(pdfPath, LinkOption.NOFOLLOW_LINKS)) {
                            continue;
                        }
                        long size = Files.size(pdfPath);
                        if (size <= 0) {
                            continue;
                        }
                        Instant pdfModified = Files.getLastModifiedTime(pdfPath, LinkOption.NOFOLLOW_LINKS)
                                .toInstant();
                        if (isExpired(pdfModified, now)) {
                            continue;
                        }
                        if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                            continue;
                        }
                        CachedMetadata meta = objectMapper.readValue(Files.readAllBytes(entry), CachedMetadata.class);
                        if (meta == null || !key.equals(meta.sha256())
                                || meta.name() == null || meta.name().isBlank()) {
                            continue;
                        }
                        Instant sortTime = meta.parsedAt() != null ? meta.parsedAt() : pdfModified;
                        candidates.add(new RecentCandidate(meta, sortTime));
                    } catch (IOException | RuntimeException ignored) {
                        // Skip unreadable or corrupted sidecar metadata.
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            log.warn("pdf_cache action=LIST_RECENT result=FAILED type={}", e.getClass().getSimpleName());
            return List.of();
        }
        candidates.sort(Comparator.comparing(RecentCandidate::sortTime).reversed());
        return candidates.stream().limit(limit).map(RecentCandidate::metadata).toList();
    }

    public Optional<CachedFile> acquire(String sha256) {
        if (!enabled || ttl.isZero() || !isValidKey(sha256)) {
            misses.increment();
            return Optional.empty();
        }
        Path target = targetPath(sha256);
        synchronized (lockFor(sha256)) {
            try {
                if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                    misses.increment();
                    return Optional.empty();
                }
                Instant now = Instant.now();
                FileTime lastModified = Files.getLastModifiedTime(target, LinkOption.NOFOLLOW_LINKS);
                if (isExpired(lastModified.toInstant(), now)) {
                    if (leaseCount(sha256) == 0 && Files.deleteIfExists(target)) {
                        deleteMetaQuietly(sha256);
                        evictions.increment();
                        refreshStats();
                    }
                    misses.increment();
                    return Optional.empty();
                }
                long size = Files.size(target);
                if (size <= 0) {
                    if (leaseCount(sha256) == 0 && Files.deleteIfExists(target)) {
                        deleteMetaQuietly(sha256);
                        evictions.increment();
                        refreshStats();
                    }
                    misses.increment();
                    return Optional.empty();
                }
                activeLeases.merge(sha256, 1, Integer::sum);
                touchQuietly(target, now);
                hits.increment();
                return Optional.of(new CachedFile(
                        new PdfTempWorkspace.Captured(target, size, sha256),
                        () -> releaseLease(sha256)));
            } catch (IOException | RuntimeException e) {
                log.warn("pdf_cache action=GET result=FAILED keyPrefix={} type={}",
                        sha256.substring(0, 8), e.getClass().getSimpleName());
                misses.increment();
                return Optional.empty();
            }
        }
    }

    @Scheduled(cron = "${app.cache.cleanup-cron:0 */10 * * * *}")
    public void scheduledCleanup() {
        if (!enabled) {
            return;
        }
        try {
            evictExpired();
        } catch (IOException | RuntimeException e) {
            log.warn("pdf_cache action=CLEANUP result=FAILED type={}", e.getClass().getSimpleName());
        }
    }

    public CleanupResult evictExpired() throws IOException {
        if (!enabled || root == null) {
            return new CleanupResult(0, 0, 0L);
        }
        Instant now = Instant.now();
        int evicted = 0;
        List<CacheEntry> surviving = new ArrayList<>();
        List<String> metaKeys = new ArrayList<>();

        try (var stream = Files.list(root)) {
            for (Path entry : stream.toList()) {
                if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                String name = entry.getFileName().toString();
                if (name.endsWith(".part")) {
                    FileTime modified = Files.getLastModifiedTime(entry, LinkOption.NOFOLLOW_LINKS);
                    if (!modified.toInstant().plus(STALE_PART_AGE).isAfter(now)) {
                        Files.deleteIfExists(entry);
                    }
                    continue;
                }
                String metaKey = extractMetaKey(name);
                if (metaKey != null) {
                    metaKeys.add(metaKey);
                    continue;
                }
                String key = extractKey(name);
                if (key == null) {
                    continue;
                }
                synchronized (lockFor(key)) {
                    if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                        continue;
                    }
                    Instant modified = Files.getLastModifiedTime(entry, LinkOption.NOFOLLOW_LINKS).toInstant();
                    if (isExpired(modified, now)) {
                        if (leaseCount(key) == 0 && Files.deleteIfExists(entry)) {
                            deleteMetaQuietly(key);
                            evicted++;
                            evictions.increment();
                            continue;
                        }
                    }
                    long size = Files.size(entry);
                    surviving.add(new CacheEntry(key, entry, size, modified));
                }
            }
        }

        long totalBytes = surviving.stream().mapToLong(CacheEntry::size).sum();
        if (maxTotalBytes > 0 && totalBytes > maxTotalBytes) {
            surviving.sort(Comparator.comparing(CacheEntry::lastModified));
            List<CacheEntry> kept = new ArrayList<>(surviving.size());
            for (CacheEntry item : surviving) {
                if (totalBytes > maxTotalBytes && leaseCount(item.key()) == 0) {
                    synchronized (lockFor(item.key())) {
                        if (leaseCount(item.key()) == 0 && Files.deleteIfExists(item.path())) {
                            deleteMetaQuietly(item.key());
                            totalBytes -= item.size();
                            evicted++;
                            evictions.increment();
                            continue;
                        }
                    }
                }
                kept.add(item);
            }
            surviving = kept;
        }

        Set<String> survivingKeys = new HashSet<>(surviving.size());
        for (CacheEntry item : surviving) {
            survivingKeys.add(item.key());
        }
        for (String metaKey : metaKeys) {
            if (!survivingKeys.contains(metaKey)) {
                synchronized (lockFor(metaKey)) {
                    if (!Files.isRegularFile(targetPath(metaKey), LinkOption.NOFOLLOW_LINKS)) {
                        deleteMetaQuietly(metaKey);
                    }
                }
            }
        }

        cachedEntries.set(surviving.size());
        cachedBytes.set(totalBytes);
        if (evicted > 0) {
            log.info("pdf_cache action=CLEANUP result=SUCCEEDED evicted={} remaining={} totalBytes={}",
                    evicted, surviving.size(), totalBytes);
        }
        return new CleanupResult(evicted, surviving.size(), totalBytes);
    }

    private boolean ensureCapacity(long incomingBytes) throws IOException {
        long usable = Files.getFileStore(root).getUsableSpace();
        if (usable - minFreeBytes < incomingBytes) {
            evictExpired();
            usable = Files.getFileStore(root).getUsableSpace();
            if (usable - minFreeBytes < incomingBytes) {
                log.warn("pdf_cache action=PUT result=SKIPPED reason=INSUFFICIENT_DISK_SPACE incomingBytes={} usableBytes={} reserveBytes={}",
                        incomingBytes, usable, minFreeBytes);
                return false;
            }
        }

        if (maxTotalBytes <= 0) {
            return true;
        }
        long projected = cachedBytes.get() + incomingBytes;
        if (projected <= maxTotalBytes) {
            return true;
        }

        evictExpired();
        if (cachedBytes.get() + incomingBytes <= maxTotalBytes) {
            return true;
        }

        List<CacheEntry> entries = scanEntries();
        entries.sort(Comparator.comparing(CacheEntry::lastModified));
        long currentTotal = entries.stream().mapToLong(CacheEntry::size).sum();
        for (CacheEntry entry : entries) {
            if (currentTotal + incomingBytes <= maxTotalBytes) {
                break;
            }
            if (leaseCount(entry.key()) != 0) {
                continue;
            }
            synchronized (lockFor(entry.key())) {
                if (leaseCount(entry.key()) == 0 && Files.deleteIfExists(entry.path())) {
                    deleteMetaQuietly(entry.key());
                    currentTotal -= entry.size();
                    evictions.increment();
                }
            }
        }
        if (currentTotal + incomingBytes > maxTotalBytes) {
            log.warn("pdf_cache action=PUT result=SKIPPED reason=QUOTA_EXCEEDED incomingBytes={} currentBytes={} maxTotalBytes={}",
                    incomingBytes, currentTotal, maxTotalBytes);
            refreshStats();
            return false;
        }
        return true;
    }

    private List<CacheEntry> scanEntries() throws IOException {
        List<CacheEntry> entries = new ArrayList<>();
        try (var stream = Files.list(root)) {
            for (Path path : stream.toList()) {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                String key = extractKey(path.getFileName().toString());
                if (key == null) {
                    continue;
                }
                long size = Files.size(path);
                Instant modified = Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toInstant();
                entries.add(new CacheEntry(key, path, size, modified));
            }
        }
        return entries;
    }

    private void refreshStats() throws IOException {
        long count = 0;
        long bytes = 0;
        try (var stream = Files.list(root)) {
            for (Path path : stream.toList()) {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                if (extractKey(path.getFileName().toString()) != null) {
                    count++;
                    bytes += Files.size(path);
                }
            }
        }
        cachedEntries.set(count);
        cachedBytes.set(bytes);
    }

    private boolean accessible() {
        return Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                && Files.isReadable(root) && Files.isWritable(root) && Files.isExecutable(root);
    }

    private boolean isExpired(Instant lastModified, Instant now) {
        return ttl.isZero() || !lastModified.plus(ttl).isAfter(now);
    }

    private Path targetPath(String sha256) {
        return root.resolve(sha256 + ".pdf");
    }

    private Path metaPath(String sha256) {
        return root.resolve(sha256 + META_SUFFIX);
    }

    private void deleteMetaQuietly(String key) {
        try {
            Files.deleteIfExists(metaPath(key));
        } catch (IOException ignored) {
            // Best-effort sidecar metadata cleanup.
        }
    }

    private Object lockFor(String key) {
        return keyLocks[Math.floorMod(key.hashCode(), KEY_LOCKS)];
    }

    private int leaseCount(String key) {
        return activeLeases.getOrDefault(key, 0);
    }

    private void releaseLease(String key) {
        activeLeases.computeIfPresent(key, (k, count) -> count <= 1 ? null : count - 1);
    }

    private static String extractKey(String filename) {
        if (!filename.endsWith(".pdf")) {
            return null;
        }
        String candidate = filename.substring(0, filename.length() - 4);
        return isValidKey(candidate) ? candidate : null;
    }

    private static String extractMetaKey(String filename) {
        if (!filename.endsWith(META_SUFFIX)) {
            return null;
        }
        String candidate = filename.substring(0, filename.length() - META_SUFFIX.length());
        return isValidKey(candidate) ? candidate : null;
    }

    private static void touchQuietly(Path path) {
        touchQuietly(path, Instant.now());
    }

    private static void touchQuietly(Path path, Instant now) {
        try {
            Files.setLastModifiedTime(path, FileTime.from(now));
        } catch (IOException ignored) {
            // Best-effort sliding expiration refresh.
        }
    }

    private static void moveReplacing(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private record CacheEntry(String key, Path path, long size, Instant lastModified) {
    }

    private record RecentCandidate(CachedMetadata metadata, Instant sortTime) {
    }

    public record CachedMetadata(
            String sha256,
            String name,
            long byteLength,
            int pageCount,
            String format,
            Instant parsedAt,
            boolean hasSignature,
            List<String> signatureLocateMethods) {
        public CachedMetadata {
            signatureLocateMethods = signatureLocateMethods == null ? List.of() : List.copyOf(signatureLocateMethods);
        }
    }

    public record CleanupResult(int evicted, int remaining, long totalBytes) {
    }

    public static final class CachedFile implements AutoCloseable {
        private final PdfTempWorkspace.Captured captured;
        private final Runnable release;
        private final AtomicBoolean closed = new AtomicBoolean();

        private CachedFile(PdfTempWorkspace.Captured captured, Runnable release) {
            this.captured = Objects.requireNonNull(captured);
            this.release = Objects.requireNonNull(release);
        }

        public PdfTempWorkspace.Captured captured() {
            return captured;
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                release.run();
            }
        }
    }
}
