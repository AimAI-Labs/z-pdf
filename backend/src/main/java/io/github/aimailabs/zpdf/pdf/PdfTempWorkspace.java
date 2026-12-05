package io.github.aimailabs.zpdf.pdf;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.github.aimailabs.zpdf.config.WorkbenchProperties;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * 请求级临时 PDF 工作区：流式限额写入并计算 SHA-256，使用完毕在 close() 中立即删除，不落盘留存。
 */
@Component("pdfTempWorkspace")
public class PdfTempWorkspace implements HealthIndicator {
    private static final Logger log = LoggerFactory.getLogger(PdfTempWorkspace.class);
    private static final HexFormat HEX = HexFormat.of();
    private final Path root;
    private final long maxBytes;
    private final long minFreeBytes;
    private final Set<Path> active = ConcurrentHashMap.newKeySet();

    public PdfTempWorkspace(WorkbenchProperties properties, MeterRegistry meters) throws IOException {
        maxBytes = properties.limits().maxUploadBytes();
        minFreeBytes = properties.temp().minFreeBytes();
        if (maxBytes < 1 || minFreeBytes < 0) {
            throw new IllegalStateException("The PDF byte limit and temp disk reserve are invalid");
        }
        String configured = properties.temp().dir();
        Path base = (configured == null || configured.isBlank())
                ? Path.of(System.getProperty("java.io.tmpdir"), "zpdf-work")
                : Path.of(configured);
        try {
            root = Files.createDirectories(base.toAbsolutePath().normalize()).toRealPath();
            if (!accessible()) {
                throw new IOException("Temp directory unavailable");
            }
        } catch (IOException | IllegalArgumentException e) {
            throw new IOException("PDF temp workspace must use a writable directory", e);
        }
        meters.gauge("zpdf.pdf.temp.active", active, Set::size);
        meters.gauge("zpdf.pdf.temp.usable.bytes", this, PdfTempWorkspace::usableSpace);
        log.info("pdf_temp_workspace root={} maxBytes={} reserveBytes={}", root, maxBytes, minFreeBytes);
    }

    public Path root() {
        return root;
    }

    private boolean accessible() {
        return Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                && Files.isReadable(root) && Files.isWritable(root) && Files.isExecutable(root);
    }

    @Override
    public Health health() {
        return accessible() && usableSpace() - minFreeBytes >= maxBytes ? Health.up().build() : Health.down().build();
    }

    private double usableSpace() {
        try {
            return Files.getFileStore(root).getUsableSpace();
        } catch (IOException e) {
            return Double.NaN;
        }
    }

    public synchronized TempFile allocate() throws IOException {
        long usable = Files.getFileStore(root).getUsableSpace();
        long available = usable - minFreeBytes;
        if (available / maxBytes <= active.size()) {
            log.warn("pdf_temp result=REJECTED reason=INSUFFICIENT_SPACE usableBytes={} reserveBytes={} active={} maxBytes={}",
                    usable, minFreeBytes, active.size(), maxBytes);
            throw new IOException("Insufficient temporary disk space for PDF processing");
        }
        Path path = Files.createTempFile(root, "pdf-", ".tmp");
        active.add(path);
        log.debug("pdf_temp result=ALLOCATED active={}", active.size());
        return new TempFile(path);
    }

    public record Captured(Path path, long size, String sha256) {
    }

    public final class TempFile implements AutoCloseable {
        private final Path path;
        private final MessageDigest digest = sha256();
        private BoundedOutput output;

        private TempFile(Path path) {
            this.path = path;
        }

        public Path path() {
            return path;
        }

        public OutputStream open() throws IOException {
            if (output != null) {
                throw new IllegalStateException("Temporary PDF output has already been opened");
            }
            output = new BoundedOutput(new DigestOutputStream(Files.newOutputStream(path), digest), maxBytes);
            return output;
        }

        public Captured capture(InputStream input) throws IOException {
            try (OutputStream out = open()) {
                input.transferTo(out);
            }
            return captured();
        }

        public Captured captured() throws IOException {
            if (output == null || !output.closed || output.size == 0 || Files.size(path) != output.size) {
                throw PdfInspection.invalid();
            }
            return new Captured(path, output.size, HEX.formatHex(digest.digest()));
        }

        @Override
        public void close() throws IOException {
            try {
                try {
                    if (output != null && !output.closed) {
                        output.close();
                    }
                } finally {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException e) {
                        log.warn("pdf_temp result=CLEANUP_FAILED type={} active={}", e.getClass().getSimpleName(),
                                active.size());
                        throw e;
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
}
