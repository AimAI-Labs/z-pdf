package io.github.aimailabs.zpdf.storage;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

@Component
public class PdfStorage implements HealthIndicator {
    private final Path staging;
    private final Path objects;
    private final Path quarantine;
    private final Path recovered;
    private final long maxBytes;
    private final long freeBytes;
    private final Set<Path> active = ConcurrentHashMap.newKeySet();

    public PdfStorage(WorkbenchProperties properties, @Value("${app.storage.min-free-bytes}") long freeBytes,
            MeterRegistry meters)
            throws IOException {
        String directory = properties.storage().dir();
        if (directory == null || directory.isBlank()) {
            throw new IllegalStateException("APP_STORAGE_DIR is required");
        }
        maxBytes = properties.limits().maxUploadBytes();
        this.freeBytes = freeBytes;
        if (maxBytes < 1 || freeBytes < 0) {
            throw new IllegalStateException("The PDF byte limit and disk reserve are invalid");
        }

        try {
            Path root = Files.createDirectories(Path.of(directory).toAbsolutePath().normalize()).toRealPath();
            staging = createChild(root, "staging");
            objects = createChild(root, "objects");
            quarantine = createChild(root, "quarantine");
            recovered = createChild(quarantine, "orphans");
            if (!accessible()) {
                throw new IOException("Storage unavailable");
            }
        } catch (IOException | IllegalArgumentException e) {
            throw new IOException("PDF storage must use writable directories on one file system");
        }
        meters.gauge("zpdf.pdf.storage.usable.bytes", this, PdfStorage::usableSpace);
    }

    private static Path createChild(Path root, String name) throws IOException {
        Path child = Files.createDirectories(root.resolve(name));
        if (!Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)
                || !Files.getFileStore(root).equals(Files.getFileStore(child))) {
            throw new IOException("Invalid storage directory");
        }
        return child;
    }

    private boolean accessible() {
        return canAccess(staging) && canAccess(objects) && canAccess(quarantine) && canAccess(recovered);
    }

    private static boolean canAccess(Path path) {
        return Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) && Files.isReadable(path)
                && Files.isWritable(path) && Files.isExecutable(path);
    }

    @Override
    public Health health() {
        return accessible() && usableSpace() - freeBytes >= maxBytes ? Health.up().build() : Health.down().build();
    }

    private double usableSpace() {
        try {
            return Files.getFileStore(staging).getUsableSpace();
        } catch (IOException e) {
            return Double.NaN;
        }
    }

    public synchronized Staged stage() throws IOException {
        long available = Files.getFileStore(staging).getUsableSpace() - freeBytes;
        if (available / maxBytes <= active.size()) {
            throw new IOException("Insufficient PDF storage");
        }
        Path path = Files.createTempFile(staging, "pdf-", ".part");
        active.add(path);
        return new Staged(path);
    }

    public Path readable(UUID key, long expectedSize) throws IOException {
        return readable(objects, key, expectedSize);
    }

    private static Path readable(Path root, UUID key, long expectedSize) throws IOException {
        Path directory = root.resolve(key.toString());
        Path file = directory.resolve("content.pdf");
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) != expectedSize) {
            throw new IntegrityFailure();
        }
        return file;
    }

    public Path checked(UUID key, long expectedSize, byte[] expectedHash) throws IOException {
        return checkedFile(readable(key, expectedSize), expectedSize, expectedHash);
    }

    public Path quarantined(Stored stored) throws IOException {
        return checkedFile(readable(quarantine, stored.key(), stored.size()), stored.size(), stored.sha256());
    }

    private static Path checkedFile(Path file, long expectedSize, byte[] expectedHash) throws IOException {
        MessageDigest digest = sha256();
        try (InputStream input = Files.newInputStream(file);
                OutputStream output = new DigestOutputStream(OutputStream.nullOutputStream(), digest)) {
            if (input.transferTo(new BoundedOutput(output, expectedSize)) != expectedSize
                    || !MessageDigest.isEqual(digest.digest(), expectedHash)) {
                throw new IntegrityFailure();
            }
        }
        return file;
    }

    public record Stored(UUID key, long size, byte[] sha256) {
    }

    enum Location {
        OBJECT, CANDIDATE
    }

    record OrphanCandidate(Path path, UUID key) {
    }

    void scan(Location location, String uuidPrefix, Instant olderThan, Consumer<OrphanCandidate> visitor)
            throws IOException {
        Path root = location == Location.OBJECT ? objects : quarantine;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(root, uuidPrefix + "*")) {
            for (Path entry : entries) {
                UUID key;
                try {
                    String name = entry.getFileName().toString();
                    key = UUID.fromString(name);
                    if (!key.toString().equals(name)) {
                        continue;
                    }
                } catch (IllegalArgumentException e) {
                    continue;
                }
                if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS) && old(entry, olderThan)) {
                    visitor.accept(new OrphanCandidate(entry, key));
                }
            }
        }
    }

    boolean isolateOrphan(Path entry, Instant olderThan) throws IOException {
        if (!old(entry, olderThan)) {
            return false;
        }
        Path target = Files.createDirectory(recovered.resolve(UUID.randomUUID().toString()));
        try {
            Files.move(entry, target.resolve("entry"), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            try {
                Files.delete(target);
            } catch (IOException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
        return true;
    }

    void isolateOldStaging(Instant olderThan) throws IOException {
        try (var entries = Files.newDirectoryStream(staging, "pdf-*.part")) {
            for (Path entry : entries) {
                if (!active.contains(entry) && Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    isolateOrphan(entry, olderThan);
                }
            }
        }
    }

    private static boolean old(Path entry, Instant cutoff) throws IOException {
        try {
            return Files.getLastModifiedTime(entry, LinkOption.NOFOLLOW_LINKS).toInstant().isBefore(cutoff);
        } catch (java.nio.file.NoSuchFileException e) {
            return false;
        }
    }

    public static final class IntegrityFailure extends IOException {
        private IntegrityFailure() {
            super("PDF object is missing or has an unexpected length or checksum");
        }
    }

    public final class Staged implements AutoCloseable {
        private final Path path;
        private final MessageDigest digest = sha256();
        private BoundedOutput output;
        private boolean published;

        private Staged(Path path) {
            this.path = path;
        }

        public Path path() {
            return path;
        }

        public OutputStream open() throws IOException {
            if (output != null) {
                throw new IllegalStateException("PDF staging output has already been opened");
            }
            output = new BoundedOutput(new DigestOutputStream(Files.newOutputStream(path), digest), maxBytes);
            return output;
        }

        // The producer closes its output before validation and publication.
        public Stored publish() throws IOException {
            return publishTo(objects);
        }

        public Stored isolate() throws IOException {
            return publishTo(quarantine);
        }

        private Stored publishTo(Path root) throws IOException {
            if (published || output == null || !output.closed || output.size == 0 || Files.size(path) != output.size) {
                throw new IOException("Staged PDF is incomplete");
            }
            try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE)) {
                channel.force(true);
            }

            UUID key = UUID.randomUUID();
            Path directory = Files.createDirectory(root.resolve(key.toString()));
            try {
                Files.move(path, directory.resolve("content.pdf"), StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                try {
                    Files.deleteIfExists(directory);
                } catch (IOException cleanup) {
                    e.addSuppressed(cleanup);
                }
                throw e;
            }
            published = true;
            synchronizeDirectory(directory);
            synchronizeDirectory(root);
            return new Stored(key, output.size, digest.digest());
        }

        @Override
        public void close() throws IOException {
            try {
                if (!published) {
                    try {
                        if (output != null) {
                            output.close();
                        }
                    } finally {
                        Files.deleteIfExists(path);
                    }
                }
            } finally {
                active.remove(path);
            }
        }
    }

    public static final class LimitExceeded extends IOException {
        private LimitExceeded() {
            super("PDF byte limit exceeded");
        }
    }

    private static final class BoundedOutput extends FilterOutputStream {
        private final long limit;
        private long size;
        private boolean closed;

        private BoundedOutput(OutputStream output, long limit) {
            super(output);
            this.limit = limit;
        }

        @Override
        public void write(int value) throws IOException {
            reserve(1);
            out.write(value);
            size++;
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            reserve(length);
            out.write(bytes, offset, length);
            size += length;
        }

        private void reserve(int length) throws IOException {
            if (closed) {
                throw new IOException("PDF output is closed");
            }
            if (length > limit - size) {
                throw new LimitExceeded();
            }
        }

        @Override
        public void close() throws IOException {
            if (!closed) {
                closed = true;
                super.close();
            }
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void synchronizeDirectory(Path directory) throws IOException {
        // Production runs on Linux; Windows development file handles cannot open directories this way.
        if (System.getProperty("os.name").equals("Linux")) {
            try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
                channel.force(true);
            }
        }
    }
}
