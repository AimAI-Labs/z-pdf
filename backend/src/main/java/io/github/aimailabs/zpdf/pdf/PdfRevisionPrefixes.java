package io.github.aimailabs.zpdf.pdf;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

import com.itextpdf.io.source.RandomAccessSourceFactory;
import com.itextpdf.kernel.pdf.MemoryLimitsAwareHandler;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.ReaderProperties;

/** Candidate revision ends and bounded access to the corresponding PDF prefixes. */
final class PdfRevisionPrefixes {
    private final byte[] bytes;
    private final List<Long> eofOffsets;

    private PdfRevisionPrefixes(byte[] bytes) {
        this.bytes = bytes;
        this.eofOffsets = List.copyOf(scanEofOffsets(bytes));
    }

    static PdfRevisionPrefixes read(Path path) throws IOException {
        return new PdfRevisionPrefixes(Files.readAllBytes(path));
    }

    byte[] bytes() {
        return bytes;
    }

    List<Long> eofOffsets() {
        return eofOffsets;
    }

    <T> T probe(long endOffset, boolean memorySaving, Function<PdfDocument, T> inspect) {
        int length = (int) Math.min(endOffset, bytes.length);
        if (length <= 0) {
            return null;
        }
        byte[] prefix = length == bytes.length ? bytes : Arrays.copyOf(bytes, length);
        var memory = new MemoryLimitsAwareHandler()
                .setMaxSizeOfSingleDecompressedPdfStream(16 * 1024 * 1024)
                .setMaxSizeOfDecompressedPdfStreamsSum(64L * 1024 * 1024);
        memory.setMaxNumberOfElementsInXrefStructure(250_000);
        try (PdfReader reader = new PdfReader(
                new RandomAccessSourceFactory().createSource(prefix),
                new ReaderProperties().setMemoryLimitsAwareHandler(memory))) {
            reader.setMemorySavingMode(memorySaving);
            try (PdfDocument doc = new PdfDocument(reader)) {
                if (reader.isEncrypted() || reader.hasRebuiltXref() || reader.hasFixedXref()) {
                    return null;
                }
                return inspect.apply(doc);
            }
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    private static List<Long> scanEofOffsets(byte[] bytes) {
        byte[] marker = { '%', '%', 'E', 'O', 'F' };
        List<Long> offsets = new ArrayList<>();
        int limit = bytes.length - marker.length;
        for (int i = 0; i <= limit; i++) {
            if (bytes[i] != marker[0]
                    || bytes[i + 1] != marker[1]
                    || bytes[i + 2] != marker[2]
                    || bytes[i + 3] != marker[3]
                    || bytes[i + 4] != marker[4]) {
                continue;
            }
            boolean validBefore = i == 0 || bytes[i - 1] == '\n' || bytes[i - 1] == '\r';
            int after = i + marker.length;
            boolean validAfter = after == bytes.length
                    || bytes[after] == '\n'
                    || bytes[after] == '\r'
                    || bytes[after] == ' ';
            if (!validBefore || !validAfter) {
                continue;
            }
            int end = after;
            while (end < bytes.length && (bytes[end] == '\r' || bytes[end] == '\n')) {
                end++;
            }
            offsets.add((long) end);
        }
        return offsets;
    }
}
