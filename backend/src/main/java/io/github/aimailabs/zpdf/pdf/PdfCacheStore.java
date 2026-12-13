package io.github.aimailabs.zpdf.pdf;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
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
    private static final Pattern CACHE_PART = Pattern.compile(
            "\\.[0-9a-f]{64}-(?:meta-)?[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\\.part");
    private static final int KEY_LOCKS = 64;

    private final boolean enabled;
    private final Path root;
    private final Duration ttl;
    private final long maxTotalBytes;
    private final long minFreeBytes;
    private final ObjectMapper objectMapper;
    final PdfCacheAccess access = new PdfCacheAccess();
    // Only put takes a stripe, always before the store monitor. Copies run outside the monitor.
    private final Set<Path> pending = new HashSet<>();
    private long reservedBytes;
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
        if (this.maxTotalBytes < 0 || (enabled && this.maxTotalBytes == 0)) {
            throw new IllegalStateException("PDF cache maxTotalBytes must be positive when enabled and never negative");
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

    public static String fallbackName(String sha256) {
        return isValidKey(sha256) ? sha256.substring(0, 12) + ".pdf" : "report.pdf";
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
        return put(captured, true);
    }

    boolean put(PdfTempWorkspace.Captured captured, boolean recordRecent) {
        if (!enabled || ttl.isZero() || captured == null || !isValidKey(captured.sha256())) {
            return false;
        }
        if (captured.size() > maxTotalBytes) {
            log.warn("pdf_cache action=PUT result=SKIPPED reason=EXCEEDS_MAX_TOTAL_BYTES bytes={} maxTotalBytes={}",
                    captured.size(), maxTotalBytes);
            return false;
        }

        String key = captured.sha256();
        Path target = targetPath(key);
        long size = captured.size();
        if (size <= 0) return false;
        synchronized (lockFor(key)) {
            try {
                Path part = root.resolve("." + key + "-" + UUID.randomUUID() + ".part");
                synchronized (this) {
                    if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                        if (Files.size(target) != size) return false;
                        touchQuietly(target);
                        return true;
                    }
                    if (leaseCount(key) != 0 || !reserve(size, part)) return false;
                }
                try {
                    Files.copy(captured.path(), part);
                    if (Files.size(part) != size) return false;
                    synchronized (this) {
                        // JSON null suppresses the legacy bare-file listing until an explicit
                        // inspection replaces it. Never overwrite a pre-existing recent entry.
                        if (!recordRecent) {
                            Files.writeString(metaPath(key), "null", StandardOpenOption.CREATE_NEW);
                        }
                        try {
                            moveReplacing(part, target);
                        } catch (IOException | RuntimeException e) {
                            if (!recordRecent) deleteMetaQuietly(key);
                            throw e;
                        }
                        releaseReservation(part, size);
                        cachedBytes.addAndGet(size);
                        cachedEntries.incrementAndGet();
                        return true;
                    }
                } finally {
                    try {
                        Files.deleteIfExists(part);
                    } finally {
                        releaseReservation(part, size);
                    }
                }
            } catch (IOException | RuntimeException e) {
                log.warn("pdf_cache action=PUT result=FAILED type={}", e.getClass().getSimpleName());
                return false;
            }
        }
    }

    private synchronized void releaseReservation(Path part, long size) {
        if (pending.remove(part)) reservedBytes -= size;
    }

    private boolean reserve(long size, Path part) throws IOException {
        long available = maxTotalBytes - reservedBytes;
        if (size > available) return false;
        long budget = available - size;
        if (cachedBytes.get() > budget || !hasFreeSpace(size)) {
            cleanup(budget);
            if (cachedBytes.get() > budget || !hasFreeSpace(size)) return false;
        }
        reservedBytes += size;
        pending.add(part);
        return true;
    }

    private boolean hasFreeSpace(long size) throws IOException {
        return Files.getFileStore(root).getUsableSpace() - minFreeBytes - reservedBytes >= size;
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

    public List<CachedMetadata> listAllCached(Integer limit) {
        if (!enabled || ttl.isZero() || root == null) {
            return List.of();
        }
        Instant now = Instant.now();
        List<RecentCandidate> candidates = new ArrayList<>();
        try (var entries = Files.newDirectoryStream(root, "*.pdf")) {
            for (Path entry : entries) {
                String key = extractKey(entry.getFileName().toString());
                if (key == null) {
                    continue;
                }
                try {
                    var attributes = Files.readAttributes(entry, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    long size = attributes.size();
                    Instant lastModified = attributes.lastModifiedTime().toInstant();
                    if (!attributes.isRegularFile() || size <= 0 || isExpired(lastModified, now)) {
                        continue;
                    }
                    Optional<CachedMetadata> metaOpt = readMetadata(key);
                    if (metaOpt.isPresent()) {
                        CachedMetadata meta = metaOpt.get();
                        Instant parsedAt = meta.parsedAt() != null ? meta.parsedAt() : lastModified;
                        Instant sortTime = parsedAt.isAfter(lastModified) ? parsedAt : lastModified;
                        CachedMetadata resolved = (meta.byteLength() != size || meta.parsedAt() == null)
                                ? new CachedMetadata(
                                        meta.sha256(),
                                        meta.name(),
                                        size,
                                        meta.pageCount(),
                                        meta.format(),
                                        parsedAt,
                                        meta.hasSignature(),
                                        meta.signatureLocateMethods())
                                : meta;
                        candidates.add(new RecentCandidate(resolved, sortTime));
                    } else if (Files.notExists(metaPath(key), LinkOption.NOFOLLOW_LINKS)) {
                        candidates.add(new RecentCandidate(
                                new CachedMetadata(key, fallbackName(key), size, 0, null, lastModified, false, List.of()),
                                lastModified));
                    }
                } catch (IOException | RuntimeException ignored) {
                    // Skip files removed concurrently during listing.
                }
            }
        } catch (IOException | RuntimeException e) {
            log.warn("pdf_cache action=LIST result=FAILED type={}", e.getClass().getSimpleName());
            return List.of();
        }

        var sorted = candidates.stream()
                .sorted(Comparator.comparing(RecentCandidate::sortTime).reversed()
                        .thenComparing(candidate -> candidate.metadata().sha256()))
                .map(RecentCandidate::metadata);
        if (limit != null && limit > 0) {
            sorted = sorted.limit(limit);
        }
        return sorted.toList();
    }

    public DeleteOutcome delete(String sha256) throws IOException {
        return deleteInternal(sha256, false);
    }

    DeleteOutcome deleteIfUnreferenced(String sha256) throws IOException {
        return deleteInternal(sha256, true);
    }

    private DeleteOutcome deleteInternal(String sha256, boolean checkReferences) throws IOException {
        if (!enabled || root == null || !isValidKey(sha256)) {
            return DeleteOutcome.NOT_FOUND;
        }
        Path target = targetPath(sha256);
        synchronized (lockFor(sha256)) {
            synchronized (this) {
                if (checkReferences && access.hasAnyAuthorization(sha256)) {
                    return DeleteOutcome.NOT_FOUND;
                }
                if (leaseCount(sha256) > 0) {
                    return DeleteOutcome.IN_USE;
                }
                if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                    deleteMetaQuietly(sha256);
                    if (!checkReferences) {
                        access.revoke(sha256);
                    }
                    return DeleteOutcome.NOT_FOUND;
                }
                long size = Files.size(target);
                boolean removed = Files.deleteIfExists(target);
                deleteMetaQuietly(sha256);
                if (!checkReferences) {
                    access.revoke(sha256);
                }
                if (!removed) {
                    return DeleteOutcome.NOT_FOUND;
                }
                cachedBytes.updateAndGet(current -> Math.max(0L, current - size));
                cachedEntries.updateAndGet(current -> Math.max(0L, current - 1L));
                log.info("pdf_cache action=DELETE result=SUCCEEDED keyPrefix={} bytes={}",
                        sha256.substring(0, 8), size);
                return DeleteOutcome.DELETED;
            }
        }
    }

    public synchronized ClearResult clearAll() throws IOException {
        if (!enabled || root == null) {
            return new ClearResult(0, 0);
        }
        int deleted = 0;
        int skipped = 0;
        List<CacheEntry> surviving = new ArrayList<>();
        List<String> metaKeys = new ArrayList<>();
        access.purge(Instant.now());

        try (var stream = Files.list(root)) {
            for (Path entry : stream.toList()) {
                if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                String name = entry.getFileName().toString();
                String metaKey = extractMetaKey(name);
                if (metaKey != null) {
                    metaKeys.add(metaKey);
                    continue;
                }
                String key = extractKey(name);
                if (key == null) {
                    continue;
                }
                long size = Files.size(entry);
                Instant modified = Files.getLastModifiedTime(entry, LinkOption.NOFOLLOW_LINKS).toInstant();
                if (leaseCount(key) > 0) {
                    skipped++;
                    surviving.add(new CacheEntry(key, entry, size, modified));
                    continue;
                }
                try {
                    if (Files.deleteIfExists(entry)) {
                        deleteMetaQuietly(key);
                        access.revoke(key);
                        deleted++;
                    }
                } catch (IOException e) {
                    skipped++;
                    surviving.add(new CacheEntry(key, entry, size, modified));
                }
            }
        }

        Set<String> survivingKeys = new HashSet<>(surviving.size());
        for (CacheEntry item : surviving) {
            survivingKeys.add(item.key());
        }
        // Hold only `this` monitor here (never `lockFor`) to match `put()` lock ordering.
        for (String metaKey : metaKeys) {
            if (!survivingKeys.contains(metaKey)
                    && Files.notExists(targetPath(metaKey), LinkOption.NOFOLLOW_LINKS)) {
                deleteMetaQuietly(metaKey);
            }
        }

        long totalSurvivingBytes = surviving.stream().mapToLong(CacheEntry::size).sum();
        cachedEntries.set(surviving.size());
        cachedBytes.set(totalSurvivingBytes);
        if (deleted > 0) {
            log.info("pdf_cache action=CLEAR result=SUCCEEDED deleted={} skipped={} remaining={}",
                    deleted, skipped, surviving.size());
        }
        return new ClearResult(deleted, skipped);
    }

    public Optional<CachedFile> acquire(String sha256) {
        if (!enabled || ttl.isZero() || !isValidKey(sha256)) {
            misses.increment();
            return Optional.empty();
        }
        Path target = targetPath(sha256);
        synchronized (this) {
            try {
                if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                    misses.increment();
                    return Optional.empty();
                }
                Instant now = Instant.now();
                FileTime lastModified = Files.getLastModifiedTime(target, LinkOption.NOFOLLOW_LINKS);
                long size = Files.size(target);
                if (size <= 0 || isExpired(lastModified.toInstant(), now)) {
                    if (leaseCount(sha256) == 0 && Files.deleteIfExists(target)) {
                        deleteMetaQuietly(sha256);
                        access.revoke(sha256);
                        evictions.increment();
                        cachedBytes.addAndGet(-size);
                        cachedEntries.decrementAndGet();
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

    public synchronized CleanupResult evictExpired() throws IOException {
        if (!enabled || root == null) {
            return new CleanupResult(0, 0, 0L);
        }
        return cleanup(maxTotalBytes - reservedBytes);
    }

    private CleanupResult cleanup(long budget) throws IOException {
        Instant now = Instant.now();
        int evicted = 0;
        List<CacheEntry> surviving = new ArrayList<>();
        List<String> metaKeys = new ArrayList<>();
        access.purge(now);

        try (var stream = Files.list(root)) {
            for (Path entry : stream.toList()) {
                if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                String name = entry.getFileName().toString();
                if (CACHE_PART.matcher(name).matches()) {
                    if (pending.contains(entry)) continue;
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
                Instant modified = Files.getLastModifiedTime(entry, LinkOption.NOFOLLOW_LINKS).toInstant();
                if (isExpired(modified, now) && leaseCount(key) == 0 && Files.deleteIfExists(entry)) {
                    deleteMetaQuietly(key);
                    access.revoke(key);
                    evicted++;
                    evictions.increment();
                    continue;
                }
                surviving.add(new CacheEntry(key, entry, Files.size(entry), modified));
            }
        }

        long totalBytes = surviving.stream().mapToLong(CacheEntry::size).sum();
        if (totalBytes > budget) {
            surviving.sort(Comparator.comparing(CacheEntry::lastModified));
            List<CacheEntry> kept = new ArrayList<>(surviving.size());
            for (CacheEntry item : surviving) {
                if (totalBytes > budget && leaseCount(item.key()) == 0 && Files.deleteIfExists(item.path())) {
                    deleteMetaQuietly(item.key());
                    access.revoke(item.key());
                    totalBytes -= item.size();
                    evicted++;
                    evictions.increment();
                    continue;
                }
                kept.add(item);
            }
            surviving = kept;
        }

        Set<String> survivingKeys = new HashSet<>(surviving.size());
        for (CacheEntry item : surviving) {
            survivingKeys.add(item.key());
        }
        // Hold only `this` monitor here (never `lockFor`) to match `put()` lock ordering.
        for (String metaKey : metaKeys) {
            if (!survivingKeys.contains(metaKey)
                    && Files.notExists(targetPath(metaKey), LinkOption.NOFOLLOW_LINKS)) {
                deleteMetaQuietly(metaKey);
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

    public enum DeleteOutcome {
        DELETED,
        NOT_FOUND,
        IN_USE
    }

    public record ClearResult(int deleted, int skipped) {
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
