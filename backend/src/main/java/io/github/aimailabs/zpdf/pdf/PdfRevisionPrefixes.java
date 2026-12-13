package io.github.aimailabs.zpdf.pdf;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import com.itextpdf.io.source.GetBufferedRandomAccessSource;
import com.itextpdf.io.source.RandomAccessSourceFactory;
import com.itextpdf.io.source.WindowRandomAccessSource;
import com.itextpdf.kernel.pdf.MemoryLimitsAwareHandler;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.ReaderProperties;

/** Candidate revision ends and bounded access to the corresponding PDF prefixes. */
record PdfRevisionPrefixes(Path path, long size, List<Long> eofOffsets) {
    private static final int MAX_CANDIDATES = 256;
    private static final String EOF = "%%EOF";

    static PdfRevisionPrefixes read(Path path) throws IOException {
        // Only the most recent candidates are needed for history and signature probes.
        long[] ends = new long[MAX_CANDIDATES];
        int count = 0;
        long position = 0;
        int matched = 0;
        byte[] block = new byte[64 * 1024];
        try (var input = Files.newInputStream(path)) {
            for (int n; (n = input.read(block)) != -1;) {
                for (int i = 0; i < n; i++, position++) {
                    int b = block[i];
                    if (b == '\r' || b == '\n') {
                        if (matched >= EOF.length()) {
                            matched = EOF.length() + 1; // Include all trailing line breaks.
                        } else {
                            matched = 0;
                        }
                        continue;
                    }
                    if (matched >= EOF.length()) {
                        boolean newLine = matched > EOF.length();
                        if (newLine || b == ' ') ends[count++ % MAX_CANDIDATES] = position;
                        matched = newLine ? 0 : -1;
                    }
                    matched = matched >= 0 && b == EOF.charAt(matched) ? matched + 1 : -1;
                }
            }
        }
        if (matched >= EOF.length()) ends[count++ % MAX_CANDIDATES] = position;
        List<Long> offsets = new ArrayList<>(Math.min(count, MAX_CANDIDATES));
        for (int i = Math.max(0, count - MAX_CANDIDATES); i < count; i++) {
            offsets.add(ends[i % MAX_CANDIDATES]);
        }
        return new PdfRevisionPrefixes(path, position, List.copyOf(offsets));
    }

    String readDelta(long start, long end, int limit) throws IOException {
        byte[] bytes = new byte[(int) Math.min(end - start, limit)];
        try (var file = new RandomAccessFile(path.toFile(), "r")) {
            file.seek(start);
            file.readFully(bytes);
        }
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }

    <T> T probe(long endOffset, boolean memorySaving, Function<PdfDocument, T> inspect) {
        long length = Math.min(endOffset, size);
        if (length <= 0) {
            return null;
        }
        var memory = new MemoryLimitsAwareHandler()
                .setMaxSizeOfSingleDecompressedPdfStream(16 * 1024 * 1024)
                .setMaxSizeOfDecompressedPdfStreamsSum(64L * 1024 * 1024);
        memory.setMaxNumberOfElementsInXrefStructure(250_000);
        try (var file = new RandomAccessFile(path.toFile(), "r");
                PdfReader reader = new PdfReader(new GetBufferedRandomAccessSource(
                        new WindowRandomAccessSource(new RandomAccessSourceFactory().createSource(file), 0, length)),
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
}
